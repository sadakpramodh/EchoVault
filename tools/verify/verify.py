#!/usr/bin/env python3
"""Verify EchoVault export hashes and, optionally, decrypt encrypted bundles."""

from __future__ import annotations

import argparse
import base64
import getpass
import hashlib
import json
import math
import re
import sys
from pathlib import Path, PurePosixPath
from typing import Any


SHA256_PATTERN = re.compile(r"^[0-9a-f]{64}$")
SAFE_PATH_PATTERN = re.compile(r"^[A-Za-z0-9._/-]+$")
SAFE_SESSION_ID_PATTERN = re.compile(r"^[A-Za-z0-9_-]+$")
LANGUAGE_TAG_PATTERN = re.compile(r"^[A-Za-z0-9-]{1,35}$")
QUALITY_FLAG_PATTERN = re.compile(r"^[a-z][a-z0-9_-]{0,63}$")
MODEL_ID_PATTERN = re.compile(r"^[a-z0-9][a-z0-9-]{1,63}$")
KEY_ENVELOPE_PATH = "keys/recording-keyset.json"
KEYSET_PASSPHRASE_AAD = b"com.echovault:keyset:passphrase:v1"
MAX_KEY_ENVELOPE_BYTES = 64 * 1024


class VerificationError(Exception):
    """Raised when an export is malformed or does not verify."""


def _reject_duplicate_keys(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    result: dict[str, Any] = {}
    for key, value in pairs:
        if key in result:
            raise VerificationError(f"Duplicate JSON field: {key}")
        result[key] = value
    return result


def _read_json(path: Path) -> dict[str, Any]:
    try:
        with path.open("r", encoding="utf-8") as source:
            value = json.load(source, object_pairs_hook=_reject_duplicate_keys)
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        raise VerificationError(f"Cannot read {path.name}: {error}") from error
    if not isinstance(value, dict):
        raise VerificationError(f"{path.name} must contain a JSON object.")
    return value


def _read_text(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except (OSError, UnicodeError) as error:
        raise VerificationError(f"Cannot read {path.name}: {error}") from error


def _srt_timestamp(milliseconds: int) -> str:
    hours, remainder = divmod(milliseconds, 3_600_000)
    minutes, remainder = divmod(remainder, 60_000)
    seconds, millis = divmod(remainder, 1_000)
    return f"{hours:02d}:{minutes:02d}:{seconds:02d},{millis:03d}"


def _render_srt(spans: list[dict[str, Any]], include_romanized: bool = False) -> str:
    ordered = sorted(
        spans,
        key=lambda span: (span["startTimeMillis"], span["endTimeMillis"]),
    )
    blocks = []
    for index, span in enumerate(ordered, start=1):
        text = span["text"].replace("\r\n", "\n").replace("\r", "\n").replace("\n", " ")
        if include_romanized:
            romanized_text = span["romanizedText"].replace("\r\n", "\n").replace("\r", "\n").replace("\n", " ")
            if romanized_text != text:
                text = f"{text}\n{romanized_text}"
        blocks.append(
            f"{index}\n{_srt_timestamp(span['startTimeMillis'])} --> "
            f"{_srt_timestamp(span['endTimeMillis'])}\n{text}"
        )
    return "\n\n".join(blocks) + ("\n" if blocks else "")


def _safe_file(root: Path, relative_path: str) -> Path:
    if (
        not isinstance(relative_path, str)
        or not relative_path
        or not SAFE_PATH_PATTERN.fullmatch(relative_path)
    ):
        raise VerificationError(f"Invalid export path: {relative_path!r}")
    pure_path = PurePosixPath(relative_path)
    if pure_path.is_absolute() or any(part in ("", ".", "..") for part in pure_path.parts):
        raise VerificationError(f"Unsafe export path: {relative_path!r}")
    resolved_root = root.resolve()
    resolved_file = (resolved_root / Path(*pure_path.parts)).resolve()
    try:
        resolved_file.relative_to(resolved_root)
    except ValueError as error:
        raise VerificationError(f"Export path escapes its folder: {relative_path}") from error
    return resolved_file


def _hash_file(path: Path) -> tuple[int, str]:
    digest = hashlib.sha256()
    byte_count = 0
    with path.open("rb") as source:
        while True:
            block = source.read(1024 * 1024)
            if not block:
                break
            byte_count += len(block)
            digest.update(block)
    return byte_count, digest.hexdigest()


def verify_export(export_folder: Path) -> dict[str, Any]:
    root = export_folder.resolve()
    if not root.is_dir():
        raise VerificationError("Export folder does not exist or is not a directory.")
    manifest_file = root / "manifest.json"
    checksum_file = root / "manifest.sha256"
    manifest_size, manifest_hash = _hash_file(manifest_file)
    expected_checksum = f"{manifest_hash}  manifest.json\n"
    try:
        checksum_text = checksum_file.read_text(encoding="ascii")
    except (OSError, UnicodeError) as error:
        raise VerificationError(f"Cannot read manifest.sha256: {error}") from error
    if checksum_text != expected_checksum:
        raise VerificationError("manifest.sha256 does not match manifest.json.")

    manifest = _read_json(manifest_file)
    if manifest.get("schemaVersion") != 1:
        raise VerificationError("Unsupported export manifest version.")
    if not isinstance(manifest.get("encryptedBundle"), bool):
        raise VerificationError("Manifest encryptedBundle field must be boolean.")
    m4a_copies_included = manifest.get("m4aCopiesIncluded", False)
    if not isinstance(m4a_copies_included, bool):
        raise VerificationError("Manifest m4aCopiesIncluded field must be boolean.")
    if m4a_copies_included and manifest["encryptedBundle"]:
        raise VerificationError("Encrypted bundles cannot include decrypted M4A copies.")
    files = manifest.get("files")
    segments = manifest.get("segments")
    gaps = manifest.get("gaps")
    transcripts = manifest.get("transcripts", [])
    if (
        not isinstance(files, list)
        or not isinstance(segments, list)
        or not isinstance(gaps, list)
        or not isinstance(transcripts, list)
    ):
        raise VerificationError("Manifest files, segments, gaps, and transcripts must be arrays.")

    verified_paths: set[str] = set()
    for record in files:
        if not isinstance(record, dict):
            raise VerificationError("Manifest file records must be objects.")
        relative_path = record.get("path")
        if relative_path in verified_paths:
            raise VerificationError(f"Duplicate manifest file path: {relative_path}")
        verified_paths.add(relative_path)
        expected_size = record.get("byteCount")
        expected_hash = record.get("sha256")
        if (
            not isinstance(expected_size, int)
            or expected_size < 0
            or not isinstance(expected_hash, str)
            or not SHA256_PATTERN.fullmatch(expected_hash)
        ):
            raise VerificationError(f"Invalid file record for {relative_path!r}.")
        file_path = _safe_file(root, relative_path)
        if not file_path.is_file():
            raise VerificationError(f"Missing exported file: {relative_path}")
        actual_size, actual_hash = _hash_file(file_path)
        if actual_size != expected_size:
            raise VerificationError(f"Byte count mismatch: {relative_path}")
        if actual_hash != expected_hash:
            raise VerificationError(f"SHA-256 mismatch: {relative_path}")

    segment_keys: set[tuple[str, int]] = set()
    for segment in segments:
        if not isinstance(segment, dict):
            raise VerificationError("Manifest segment records must be objects.")
        session_id = segment.get("sessionId")
        segment_index = segment.get("segmentIndex")
        relative_path = segment.get("path")
        if (
            not isinstance(session_id, str)
            or not SAFE_SESSION_ID_PATTERN.fullmatch(session_id)
            or not isinstance(segment_index, int)
            or segment_index <= 0
            or not isinstance(segment.get("encrypted"), bool)
            or segment.get("encrypted") != manifest["encryptedBundle"]
        ):
            raise VerificationError("Invalid segment metadata in manifest.")
        key = (session_id, segment_index)
        if key in segment_keys:
            raise VerificationError(f"Duplicate segment entry: {session_id}/{segment_index}")
        segment_keys.add(key)
        if relative_path not in verified_paths:
            raise VerificationError(f"Segment references an unverified file: {relative_path}")
        _safe_file(root, relative_path)
        m4a_path = segment.get("m4aPath")
        if m4a_path is None:
            if m4a_copies_included:
                raise VerificationError("Manifest is missing an expected M4A segment copy.")
        elif (
            not isinstance(m4a_path, str)
            or not m4a_path.endswith(".m4a")
            or m4a_path not in verified_paths
            or manifest["encryptedBundle"]
            or not m4a_copies_included
        ):
            raise VerificationError(f"Invalid or unverified M4A copy path: {m4a_path!r}.")
        else:
            _safe_file(root, m4a_path)

    for gap in gaps:
        if not isinstance(gap, dict):
            raise VerificationError("Manifest gap records must be objects.")
        start = gap.get("startElapsedRealtimeNanos")
        end = gap.get("endElapsedRealtimeNanos")
        if (
            not isinstance(gap.get("sessionId"), str)
            or not SAFE_SESSION_ID_PATTERN.fullmatch(gap["sessionId"])
            or not isinstance(start, int)
            or start < 0
            or (end is not None and (not isinstance(end, int) or end < start))
            or not isinstance(gap.get("reason"), str)
        ):
            raise VerificationError("Invalid gap metadata in manifest.")

    if manifest["encryptedBundle"] and transcripts:
        raise VerificationError("Encrypted bundles cannot include plaintext transcripts.")
    transcript_keys: set[tuple[str, int]] = set()
    declared_transcript_paths: set[str] = set()
    for transcript in transcripts:
        if not isinstance(transcript, dict):
            raise VerificationError("Manifest transcript records must be objects.")
        session_id = transcript.get("sessionId")
        segment_index = transcript.get("segmentIndex")
        language_tags = transcript.get("languageTags")
        model_id = transcript.get("modelId")
        model_revision = transcript.get("modelRevision")
        revision_count = transcript.get("revisionCount")
        quality_flags = transcript.get("qualityFlags")
        if (
            not isinstance(session_id, str)
            or not SAFE_SESSION_ID_PATTERN.fullmatch(session_id)
            or not isinstance(segment_index, int)
            or isinstance(segment_index, bool)
            or segment_index <= 0
            or (session_id, segment_index) not in segment_keys
            or not isinstance(language_tags, list)
            or not language_tags
            or any(not isinstance(tag, str) or not LANGUAGE_TAG_PATTERN.fullmatch(tag) for tag in language_tags)
            or not isinstance(model_id, str)
            or not MODEL_ID_PATTERN.fullmatch(model_id)
            or not isinstance(model_revision, str)
            or not SHA256_PATTERN.fullmatch(model_revision)
            or not isinstance(revision_count, int)
            or isinstance(revision_count, bool)
            or revision_count < 0
            or not isinstance(quality_flags, list)
            or any(
                not isinstance(flag, str) or not QUALITY_FLAG_PATTERN.fullmatch(flag)
                for flag in quality_flags
            )
        ):
            raise VerificationError("Invalid transcript metadata in manifest.")
        transcript_key = (session_id, segment_index)
        if transcript_key in transcript_keys:
            raise VerificationError(f"Duplicate transcript entry: {session_id}/{segment_index}")
        transcript_keys.add(transcript_key)

        base_path = f"transcripts/{session_id}/segment-{segment_index:06d}"
        paths = {
            "txtPath": f"{base_path}.txt",
            "srtPath": f"{base_path}.srt",
            "jsonPath": f"{base_path}.json",
        }
        for field, expected_path in paths.items():
            relative_path = transcript.get(field)
            if relative_path != expected_path or relative_path not in verified_paths:
                raise VerificationError(f"Transcript references an unverified {field}.")
            _safe_file(root, relative_path)
            declared_transcript_paths.add(relative_path)

        document = _read_json(_safe_file(root, paths["jsonPath"]))
        document_version = document.get("schemaVersion")
        if (
            document_version not in (1, 2)
            or document.get("sessionId") != session_id
            or document.get("segmentIndex") != segment_index
            or document.get("languageTags") != language_tags
            or document.get("modelId") != model_id
            or document.get("modelRevision") != model_revision
            or document.get("revisionCount") != revision_count
            or document.get("qualityFlags") != quality_flags
            or not isinstance(document.get("text"), str)
            or not isinstance(document.get("spans"), list)
            or (document_version == 2 and not isinstance(document.get("romanizedText"), str))
        ):
            raise VerificationError("Transcript JSON does not match its manifest metadata.")
        spans = document["spans"]
        for span in spans:
            if not isinstance(span, dict):
                raise VerificationError("Transcript spans must be objects.")
            start = span.get("startTimeMillis")
            end = span.get("endTimeMillis")
            confidence = span.get("confidence")
            language_tag = span.get("languageTag")
            if (
                not isinstance(start, int)
                or isinstance(start, bool)
                or start < 0
                or not isinstance(end, int)
                or isinstance(end, bool)
                or end <= start
                or not isinstance(span.get("text"), str)
                or not span["text"]
                or (
                    document_version == 2
                    and not isinstance(span.get("romanizedText"), str)
                )
                or (language_tag is not None and (
                    not isinstance(language_tag, str)
                    or not LANGUAGE_TAG_PATTERN.fullmatch(language_tag)
                ))
                or (confidence is not None and (
                    isinstance(confidence, bool)
                    or not isinstance(confidence, (int, float))
                    or not math.isfinite(confidence)
                    or not 0 <= confidence <= 1
                ))
            ):
                raise VerificationError("Invalid transcript span metadata.")
        expected_txt = document["text"]
        if document_version == 2 and document["romanizedText"] != document["text"]:
            expected_txt = (
                f"{document['text']}\n\nRomanized:\n{document['romanizedText']}"
            )
        if _read_text(_safe_file(root, paths["txtPath"])) != expected_txt:
            raise VerificationError("Transcript TXT does not match the JSON transcript.")
        if _read_text(_safe_file(root, paths["srtPath"])) != _render_srt(
            spans,
            include_romanized=document_version == 2,
        ):
            raise VerificationError("Transcript SRT does not match the JSON timestamps and text.")

    unlisted_transcript_paths = {
        path for path in verified_paths if path.startswith("transcripts/")
    } - declared_transcript_paths
    if unlisted_transcript_paths:
        raise VerificationError("Export contains transcript files not listed in the manifest.")

    if not segments:
        raise VerificationError("Manifest contains no audio segments.")
    if manifest["encryptedBundle"] and KEY_ENVELOPE_PATH not in verified_paths:
        raise VerificationError("Encrypted bundle is missing its wrapped recovery keyset.")
    if not manifest["encryptedBundle"] and KEY_ENVELOPE_PATH in verified_paths:
        raise VerificationError("Decrypted export must not contain a wrapped keyset.")
    return manifest


def _decode_base64(value: Any, field: str) -> bytes:
    if not isinstance(value, str) or not value:
        raise VerificationError(f"Invalid recovery key envelope field: {field}.")
    try:
        return base64.b64decode(value + "=" * (-len(value) % 4), validate=True)
    except (ValueError, base64.binascii.Error) as error:
        raise VerificationError(f"Invalid base64 in recovery key envelope field: {field}.") from error


def _unlock_keyset(envelope_path: Path, passphrase: str) -> bytes:
    if envelope_path.stat().st_size > MAX_KEY_ENVELOPE_BYTES:
        raise VerificationError("Recovery key envelope is too large.")
    envelope = _read_json(envelope_path)
    n, r, p = envelope.get("scryptN"), envelope.get("scryptR"), envelope.get("scryptP")
    if (
        envelope.get("schemaVersion") != 1
        or not isinstance(n, int)
        or n < 16_384
        or n > 1_048_576
        or n & (n - 1)
        or not isinstance(r, int)
        or r < 1
        or r > 16
        or not isinstance(p, int)
        or p < 1
        or p > 8
    ):
        raise VerificationError("Unsupported or unsafe recovery key envelope parameters.")
    salt = _decode_base64(envelope.get("salt"), "salt")
    wrapped = _decode_base64(envelope.get("passphraseWrappedKeyset"), "passphraseWrappedKeyset")
    if len(salt) != 16 or len(wrapped) <= 12 + 16:
        raise VerificationError("Recovery key envelope is incomplete.")
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM

        key = hashlib.scrypt(
            passphrase.encode("utf-8"),
            salt=salt,
            n=n,
            r=r,
            p=p,
            dklen=32,
            maxmem=128 * 1024 * 1024,
        )
        return AESGCM(key).decrypt(wrapped[:12], wrapped[12:], KEYSET_PASSPHRASE_AAD)
    except ImportError as error:
        raise VerificationError(
            "Passphrase decryption requires the optional tools/verify/requirements.txt packages."
        ) from error
    except Exception as error:
        raise VerificationError("Recovery passphrase is incorrect or the key envelope is damaged.") from error


def verify_encrypted_segments(export_folder: Path, manifest: dict[str, Any], passphrase: str) -> int:
    keyset_bytes = _unlock_keyset(export_folder / KEY_ENVELOPE_PATH, passphrase)
    try:
        import tink
        from tink import secret_key_access, streaming_aead

        streaming_aead.register()
        keyset_handle = tink.json_proto_keyset_format.parse(
            keyset_bytes.decode("utf-8"),
            secret_key_access.TOKEN,
        )
        primitive = keyset_handle.primitive(streaming_aead.StreamingAead)
    except ImportError as error:
        raise VerificationError(
            "Streaming decryption requires the optional tools/verify/requirements.txt packages."
        ) from error
    except Exception as error:
        raise VerificationError("The recovery passphrase did not unlock a valid Tink keyset.") from error
    finally:
        keyset_bytes = b""

    verified_count = 0
    for segment in manifest["segments"]:
        relative_path = segment["path"]
        source_path = _safe_file(export_folder, relative_path)
        associated_data = (
            f"com.echovault:segment:v1:{segment['sessionId']}:{source_path.name}"
        ).encode("utf-8")
        try:
            with source_path.open("rb") as source:
                with primitive.new_decrypting_stream(source, associated_data) as decrypted:
                    while decrypted.read(64 * 1024):
                        pass
        except Exception as error:
            raise VerificationError(
                f"Could not authenticate/decrypt encrypted segment {relative_path}."
            ) from error
        verified_count += 1
    return verified_count


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export_folder", type=Path, help="EchoVault export folder")
    parser.add_argument(
        "--decrypt",
        action="store_true",
        help="Prompt for the recovery passphrase and authenticate/decrypt encrypted bundle segments",
    )
    arguments = parser.parse_args()

    try:
        manifest = verify_export(arguments.export_folder)
        if arguments.decrypt:
            if not manifest["encryptedBundle"]:
                raise VerificationError("--decrypt applies only to an encrypted bundle.")
            count = verify_encrypted_segments(
                arguments.export_folder,
                manifest,
                getpass.getpass("Recovery passphrase: "),
            )
            print(
                f"Verified {len(manifest['files'])} file(s), manifest SHA-256, "
                f"and authenticated decryption of {count} segment(s)."
            )
        else:
            print(
                f"Verified {len(manifest['files'])} file(s), {len(manifest['segments'])} segment(s), "
                "and manifest SHA-256."
            )
        return 0
    except (VerificationError, OSError) as error:
        print(f"Verification failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
