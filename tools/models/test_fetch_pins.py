import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from urllib.parse import parse_qs
from urllib.error import HTTPError
from unittest.mock import patch

from fetch_pins import FetchError, fetch_catalog, main


REVISION = "a" * 40
WEIGHTS_SHA256 = "b" * 64
TOKENS = b"abc"


class FakeResponse:
    def __init__(self, payload):
        self.payload = payload

    def read(self, size=-1):
        if isinstance(self.payload, bytes):
            payload = self.payload
            self.payload = b""
            return payload
        payload = json.dumps(self.payload).encode("utf-8")
        self.payload = {}
        return payload

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, traceback):
        return False


class FetchPinsTests(unittest.TestCase):
    def setUp(self):
        self.candidate = {
            "models": [
                {
                    "id": "sample-model",
                    "repo": "owner/model",
                    "adapter": "sample-adapter",
                    "languageTags": ["en"],
                    "files": ["weights.onnx", "tokens.txt"],
                    "gatedAccepted": False,
                }
            ]
        }
        self.info = {
            "sha": REVISION,
            "gated": False,
        }
        self.repository_info = {
            "gated": False,
            "cardData": {"license": "mit"},
        }

    def test_records_full_revision_lfs_and_download_hashes_and_license(self):
        paths_info = [
            {
                "path": "weights.onnx",
                "size": 512,
                "lfs": {"oid": f"sha256:{WEIGHTS_SHA256}", "size": 512},
            },
            {"path": "tokens.txt", "size": len(TOKENS)},
        ]
        calls = []

        def open_url(request, timeout):
            calls.append(request)
            if request.full_url.endswith("/revision/main"):
                return FakeResponse(self.info)
            if request.full_url.endswith("?full=true"):
                return FakeResponse(self.repository_info)
            if request.full_url.endswith(f"/paths-info/{REVISION}"):
                self.assertEqual(
                    parse_qs(request.data.decode("utf-8")),
                    {"paths": ["weights.onnx", "tokens.txt"], "expand": ["false"]},
                )
                return FakeResponse(paths_info)
            if request.full_url.endswith("/resolve/" + REVISION + "/tokens.txt"):
                return FakeResponse(TOKENS)
            self.fail(f"Unexpected URL: {request.full_url}")

        catalog = fetch_catalog(self.candidate, opener=open_url)
        model = catalog["models"][0]

        self.assertEqual(model["revision"], REVISION)
        self.assertEqual(model["license"]["id"], "mit")
        self.assertFalse(model["gated"])
        self.assertEqual(model["files"][0]["sizeBytes"], 512)
        self.assertEqual(model["files"][0]["sha256"], WEIGHTS_SHA256)
        self.assertEqual(model["files"][1]["sizeBytes"], len(TOKENS))
        self.assertEqual(model["files"][1]["sha256"], hashlib.sha256(TOKENS).hexdigest())
        self.assertEqual(len(calls), 4)

    def test_refuses_non_lfs_download_with_wrong_reported_size(self):
        paths_info = [
            {"path": "weights.onnx", "size": 512},
            {"path": "tokens.txt", "size": len(TOKENS) + 1},
        ]

        def open_url(request, timeout):
            if request.full_url.endswith("/revision/main"):
                return FakeResponse(self.info)
            if request.full_url.endswith("?full=true"):
                return FakeResponse(self.repository_info)
            if request.full_url.endswith(f"/paths-info/{REVISION}"):
                return FakeResponse(paths_info)
            if request.full_url.endswith("/resolve/" + REVISION + "/weights.onnx"):
                return FakeResponse(b"x" * 512)
            if request.full_url.endswith("/resolve/" + REVISION + "/tokens.txt"):
                return FakeResponse(TOKENS)
            self.fail(f"Unexpected URL: {request.full_url}")

        with self.assertRaisesRegex(FetchError, "Downloaded size does not match"):
            fetch_catalog(self.candidate, opener=open_url)

    def test_refuses_gated_repository_without_explicit_acceptance(self):
        self.repository_info["gated"] = "manual"

        def open_url(request, timeout):
            if request.full_url.endswith("/revision/main"):
                return FakeResponse(self.info)
            return FakeResponse(self.repository_info)

        with self.assertRaisesRegex(FetchError, "gated"):
            fetch_catalog(self.candidate, opener=open_url)

    def test_refuses_abbreviated_revision(self):
        self.info["sha"] = REVISION[:7]

        with self.assertRaisesRegex(FetchError, "40-character"):
            fetch_catalog(self.candidate, opener=lambda request, timeout: FakeResponse(self.info))

    def test_requires_explicit_gating_status(self):
        self.repository_info.pop("gated")
        self.info.pop("gated")

        def open_url(request, timeout):
            if request.full_url.endswith("/revision/main"):
                return FakeResponse(self.info)
            return FakeResponse(self.repository_info)

        with self.assertRaisesRegex(FetchError, "no gating status"):
            fetch_catalog(self.candidate, opener=open_url)

    def test_403_reports_network_block(self):
        def forbidden(request, timeout):
            raise HTTPError(request.full_url, 403, "Forbidden", {}, None)

        with self.assertRaisesRegex(FetchError, "network blocks Hugging Face"):
            fetch_catalog(self.candidate, opener=forbidden)

    def test_cli_keeps_existing_output_when_fetch_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            candidates_path = root / "candidates.json"
            output_path = root / "pinned.json"
            candidates_path.write_text(json.dumps(self.candidate), encoding="utf-8")
            output_path.write_text("existing catalog\n", encoding="utf-8")

            with patch("fetch_pins.urlopen", side_effect=HTTPError("https://hf", 403, "Forbidden", {}, None)):
                result = main(["--candidates", str(candidates_path), "--output", str(output_path)])

            self.assertEqual(result, 2)
            self.assertEqual(output_path.read_text(encoding="utf-8"), "existing catalog\n")


if __name__ == "__main__":
    unittest.main()
