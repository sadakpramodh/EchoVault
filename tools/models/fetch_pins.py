#!/usr/bin/env python3
"""Resolve Hugging Face model candidates into a fully verified pin catalog.

Usage:
    python tools/models/fetch_pins.py \
        --candidates tools/models/candidates.json \
        --output tools/models/catalog.pinned.json

The output is replaced atomically only after every repository and file has
complete revision, size, checksum, licence, and gating metadata.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
import tempfile
from pathlib import Path
from typing import Any, Callable
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen


API_BASE = "https://huggingface.co"
USER_AGENT = "EchoVault-model-pin-fetcher/1.0"
SHA256_PATTERN = re.compile(r"^[0-9a-fA-F]{64}$")
REVISION_PATTERN = re.compile(r"^[0-9a-fA-F]{40}$")


class FetchError(RuntimeError):
    """A metadata or artifact pin could not be verified."""


def _request(
    url: str,
    *,
    data: bytes | None = None,
    content_type: str = "application/json",
    timeout: float,
    opener: Callable[..., Any],
) -> Any:
    request = Request(
        url,
        data=data,
        headers={
            "Accept": "application/json" if data is not None or "/api/" in url else "*/*",
            "Content-Type": content_type,
            "User-Agent": USER_AGENT,
        },
        method="POST" if data is not None else "GET",
    )
    try:
        return opener(request, timeout=timeout)
    except HTTPError as error:
        if error.code == 403:
            error.close()
            raise FetchError(
                "network blocks Hugging Face (HTTP 403); check the proxy, VPN, or network route"
            ) from error
        error.close()
        raise FetchError(f"Hugging Face request failed with HTTP {error.code}: {url}") from error
    except (URLError, TimeoutError, OSError) as error:
        raise FetchError(
            f"network blocks Hugging Face or is unavailable ({error}); check the proxy, VPN, or network route"
        ) from error


def _read_json(
    url: str,
    *,
    timeout: float,
    opener: Callable[..., Any],
    data: bytes | None = None,
    content_type: str = "application/json",
) -> Any:
    with _request(
        url,
        data=data,
        content_type=content_type,
        timeout=timeout,
        opener=opener,
    ) as response:
        try:
            return json.loads(response.read().decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise FetchError(f"Hugging Face returned invalid JSON: {url}") from error


def _repo_url_path(repo: str) -> str:
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo):
        raise FetchError(f"Invalid Hugging Face repository ID: {repo!r}")
    return quote(repo, safe="/")


def _file_path(path: str) -> str:
    if (
        not path
        or path.startswith("/")
        or "\\" in path
        or any(part in ("", ".", "..") for part in path.split("/"))
    ):
        raise FetchError(f"Invalid repository file path: {path!r}")
    return quote(path, safe="/")


def _license_id(metadata: dict[str, Any]) -> str:
    card_data = metadata.get("cardData")
    card_data = card_data if isinstance(card_data, dict) else {}
    license_value = card_data.get("license", metadata.get("license"))
    if isinstance(license_value, dict):
        license_value = license_value.get("id")
    if isinstance(license_value, str) and license_value.strip():
        return license_value.strip()

    tags = metadata.get("tags")
    if isinstance(tags, list):
        for tag in tags:
            if isinstance(tag, str) and tag.startswith("license:") and tag[8:]:
                return tag[8:]
    raise FetchError("Hugging Face repository metadata has no declared licence")


def _is_gated(metadata: dict[str, Any]) -> bool:
    gated = metadata.get("gated", False)
    if isinstance(gated, str):
        return gated.strip().lower() not in ("", "false", "none", "disabled")
    return bool(gated)


def _sha256_file(
    url: str,
    *,
    timeout: float,
    opener: Callable[..., Any],
) -> tuple[int, str]:
    digest = hashlib.sha256()
    size = 0
    with _request(url, timeout=timeout, opener=opener) as response:
        while True:
            block = response.read(1024 * 1024)
            if not block:
                break
            size += len(block)
            digest.update(block)
    return size, digest.hexdigest()


def _file_info(record: dict[str, Any]) -> tuple[int, str]:
    lfs = record.get("lfs")
    lfs = lfs if isinstance(lfs, dict) else {}
    size = record.get("size")
    if size is None:
        size = lfs.get("size")
    try:
        size = int(size)
    except (TypeError, ValueError) as error:
        raise FetchError(f"File metadata has no valid size: {record.get('path')!r}") from error
    if size < 0:
        raise FetchError(f"File metadata has a negative size: {record.get('path')!r}")

    lfs_hash = lfs.get("sha256")
    if not lfs_hash:
        oid = lfs.get("oid")
        if isinstance(oid, str):
            lfs_hash = oid.removeprefix("sha256:")
    if isinstance(lfs_hash, str) and SHA256_PATTERN.fullmatch(lfs_hash):
        return size, lfs_hash.lower()
    raise FetchError(f"File metadata has no valid LFS SHA-256: {record.get('path')!r}")


def fetch_catalog(
    candidates: dict[str, Any],
    *,
    api_base: str = API_BASE,
    timeout: float = 30.0,
    opener: Callable[..., Any] | None = None,
) -> dict[str, Any]:
    """Fetch all candidate pins in memory; raise rather than return partial results."""
    opener = opener or urlopen
    models = candidates.get("models")
    if not isinstance(models, list) or not models:
        raise FetchError("Candidate input must contain a non-empty 'models' list")

    catalog_models: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    for candidate in models:
        if not isinstance(candidate, dict):
            raise FetchError("Each model candidate must be a JSON object")
        model_id = candidate.get("id")
        repo = candidate.get("repo")
        files = candidate.get("files")
        if not isinstance(model_id, str) or not model_id.strip() or model_id in seen_ids:
            raise FetchError(f"Missing or duplicate model ID: {model_id!r}")
        if not isinstance(repo, str):
            raise FetchError(f"Model {model_id!r} has no repository ID")
        if not isinstance(files, list) or not files or any(not isinstance(path, str) for path in files):
            raise FetchError(f"Model {model_id!r} must list one or more repository file paths")
        if len(set(files)) != len(files):
            raise FetchError(f"Model {model_id!r} contains duplicate file paths")
        seen_ids.add(model_id)

        repo_path = _repo_url_path(repo)
        revision_url = f"{api_base}/api/models/{repo_path}/revision/main"
        metadata = _read_json(revision_url, timeout=timeout, opener=opener)
        if not isinstance(metadata, dict):
            raise FetchError(f"Unexpected revision metadata for {repo}")
        revision = metadata.get("sha")
        if not isinstance(revision, str) or not REVISION_PATTERN.fullmatch(revision):
            raise FetchError(f"Hugging Face returned no full 40-character revision SHA for {repo}")
        revision = revision.lower()

        repository_metadata = _read_json(
            f"{api_base}/api/models/{repo_path}?full=true",
            timeout=timeout,
            opener=opener,
        )
        if not isinstance(repository_metadata, dict):
            raise FetchError(f"Unexpected repository metadata for {repo}")
        try:
            license_id = _license_id(repository_metadata)
        except FetchError:
            license_id = _license_id(metadata)
        if "gated" in repository_metadata:
            gated = _is_gated(repository_metadata)
        elif "gated" in metadata:
            gated = _is_gated(metadata)
        else:
            raise FetchError(f"Hugging Face repository metadata has no gating status for {repo}")
        if gated and candidate.get("gatedAccepted") is not True:
            raise FetchError(
                f"Repository {repo} is gated and has no explicit user acceptance in the candidate input"
            )

        safe_paths = [_file_path(path) for path in files]
        info_url = f"{api_base}/api/models/{repo_path}/paths-info/{revision}"
        paths_body = urlencode(
            [("paths", path) for path in files] + [("expand", "false")]
        ).encode("utf-8")
        path_records = _read_json(
            info_url,
            timeout=timeout,
            opener=opener,
            data=paths_body,
            content_type="application/x-www-form-urlencoded",
        )
        if isinstance(path_records, dict):
            path_records = path_records.get("paths", path_records.get("files"))
        if not isinstance(path_records, list):
            raise FetchError(f"Hugging Face returned invalid file metadata for {repo}")
        records_by_path = {
            record.get("path"): record
            for record in path_records
            if isinstance(record, dict) and isinstance(record.get("path"), str)
        }

        pinned_files: list[dict[str, Any]] = []
        for path, safe_path in zip(files, safe_paths):
            record = records_by_path.get(path)
            if record is None:
                raise FetchError(f"Repository {repo} has no file {path!r} at {revision}")
            if isinstance(record.get("lfs"), dict):
                size, digest = _file_info(record)
            else:
                resolved_url = f"{api_base}/{repo_path}/resolve/{revision}/{safe_path}"
                size, digest = _sha256_file(
                    resolved_url,
                    timeout=timeout,
                    opener=opener,
                )
                expected_size = record.get("size")
                if expected_size is not None and int(expected_size) != size:
                    raise FetchError(
                        f"Downloaded size does not match metadata for {repo}:{path}"
                    )
            pinned_files.append(
                {
                    "path": path,
                    "sizeBytes": size,
                    "sha256": digest,
                    "url": f"{api_base}/{repo_path}/resolve/{revision}/{safe_path}",
                }
            )

        output_model = {
            key: value
            for key, value in candidate.items()
            if key not in ("files", "gatedAccepted")
        }
        output_model.update(
            {
                "repo": repo,
                "revision": revision,
                "license": {
                    "id": license_id,
                    "url": f"{api_base}/{repo_path}/tree/{revision}",
                },
                "gated": gated,
                "files": pinned_files,
            }
        )
        catalog_models.append(output_model)

    return {"schemaVersion": 1, "models": catalog_models}


def write_catalog(catalog: dict[str, Any], output_path: Path) -> None:
    """Replace the destination atomically; never leave a partially written catalog."""
    output_path.parent.mkdir(parents=True, exist_ok=True)
    temporary_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            dir=output_path.parent,
            prefix=f".{output_path.name}.",
            suffix=".tmp",
            delete=False,
        ) as temporary_file:
            temporary_path = Path(temporary_file.name)
            json.dump(catalog, temporary_file, ensure_ascii=False, indent=2)
            temporary_file.write("\n")
            temporary_file.flush()
            os.fsync(temporary_file.fileno())
        os.replace(temporary_path, output_path)
    finally:
        if temporary_path is not None and temporary_path.exists():
            temporary_path.unlink()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidates", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--timeout", type=float, default=30.0)
    arguments = parser.parse_args(argv)
    try:
        candidates = json.loads(arguments.candidates.read_text(encoding="utf-8"))
        catalog = fetch_catalog(candidates, timeout=arguments.timeout)
        write_catalog(catalog, arguments.output)
    except FetchError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    except (OSError, json.JSONDecodeError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    print(f"Wrote verified model pins to {arguments.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
