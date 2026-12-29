import base64
import hashlib
import io
import json
import tempfile
import unittest
from pathlib import Path

from verify import (
    KEYSET_PASSPHRASE_AAD,
    VerificationError,
    verify_encrypted_segments,
    verify_export,
)


class VerifyExportTest(unittest.TestCase):
    def test_accepts_and_checks_txt_srt_json_transcript_exports(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            session_id = "transcript-session"
            audio_path = root / "sessions" / session_id / "segment-000001.aac"
            transcript_root = root / "transcripts" / session_id
            audio_path.parent.mkdir(parents=True)
            transcript_root.mkdir(parents=True)
            audio_path.write_bytes(b"audio")
            (transcript_root / "segment-000001.txt").write_text("Hello world", encoding="utf-8")
            (transcript_root / "segment-000001.srt").write_text(
                "1\n00:00:00,100 --> 00:00:00,850\nHello world\n",
                encoding="utf-8",
            )
            document = {
                "schemaVersion": 1,
                "sessionId": session_id,
                "segmentIndex": 1,
                "languageTags": ["en"],
                "modelId": "whisper-base-multilingual",
                "modelRevision": "a" * 64,
                "revisionCount": 2,
                "qualityFlags": ["revision_history_present"],
                "text": "Hello world",
                "spans": [
                    {
                        "startTimeMillis": 100,
                        "endTimeMillis": 850,
                        "text": "Hello world",
                        "languageTag": "en",
                        "confidence": None,
                    }
                ],
            }
            json_path = transcript_root / "segment-000001.json"
            json_path.write_text(json.dumps(document), encoding="utf-8")
            file_paths = [
                (f"sessions/{session_id}/segment-000001.aac", audio_path),
                (f"transcripts/{session_id}/segment-000001.txt", transcript_root / "segment-000001.txt"),
                (f"transcripts/{session_id}/segment-000001.srt", transcript_root / "segment-000001.srt"),
                (f"transcripts/{session_id}/segment-000001.json", json_path),
            ]
            records = []
            for relative_path, file_path in file_paths:
                contents = file_path.read_bytes()
                records.append(
                    {
                        "path": relative_path,
                        "byteCount": len(contents),
                        "sha256": hashlib.sha256(contents).hexdigest(),
                    }
                )
            manifest = {
                "schemaVersion": 1,
                "createdWallTimeMillis": 1,
                "encryptedBundle": False,
                "m4aCopiesIncluded": False,
                "files": records,
                "segments": [
                    {
                        "sessionId": session_id,
                        "segmentIndex": 1,
                        "path": records[0]["path"],
                        "encrypted": False,
                    }
                ],
                "gaps": [],
                "transcripts": [
                    {
                        "sessionId": session_id,
                        "segmentIndex": 1,
                        "languageTags": ["en"],
                        "modelId": "whisper-base-multilingual",
                        "modelRevision": "a" * 64,
                        "revisionCount": 2,
                        "qualityFlags": ["revision_history_present"],
                        "txtPath": f"transcripts/{session_id}/segment-000001.txt",
                        "srtPath": f"transcripts/{session_id}/segment-000001.srt",
                        "jsonPath": f"transcripts/{session_id}/segment-000001.json",
                    }
                ],
            }

            def save_manifest() -> None:
                manifest_bytes = json.dumps(manifest).encode("utf-8")
                (root / "manifest.json").write_bytes(manifest_bytes)
                (root / "manifest.sha256").write_text(
                    f"{hashlib.sha256(manifest_bytes).hexdigest()}  manifest.json\n",
                    encoding="ascii",
                )

            save_manifest()
            verified = verify_export(root)
            self.assertEqual(["en"], verified["transcripts"][0]["languageTags"])

            telugu_text = "నేను ఇంటికి వెళ్తున్నాను"
            romanized_text = "nenu intiki veltunnanu"
            document.update(
                schemaVersion=2,
                languageTags=["te"],
                modelId="indicconformer-te",
                text=telugu_text,
                romanizedText=romanized_text,
            )
            document["spans"][0].update(
                text=telugu_text,
                languageTag="te",
                romanizedText=romanized_text,
            )
            json_path.write_text(json.dumps(document), encoding="utf-8")
            (transcript_root / "segment-000001.txt").write_text(
                f"{telugu_text}\n\nRomanized:\n{romanized_text}",
                encoding="utf-8",
            )
            (transcript_root / "segment-000001.srt").write_text(
                f"1\n00:00:00,100 --> 00:00:00,850\n{telugu_text}\n{romanized_text}\n",
                encoding="utf-8",
            )
            manifest["transcripts"][0].update(
                languageTags=["te"],
                modelId="indicconformer-te",
            )
            manifest["files"] = []
            for relative_path, file_path in file_paths:
                contents = file_path.read_bytes()
                manifest["files"].append(
                    {
                        "path": relative_path,
                        "byteCount": len(contents),
                        "sha256": hashlib.sha256(contents).hexdigest(),
                    }
                )
            save_manifest()
            verified = verify_export(root)
            self.assertEqual(["te"], verified["transcripts"][0]["languageTags"])

            manifest["encryptedBundle"] = True
            manifest["segments"][0]["encrypted"] = True
            save_manifest()
            with self.assertRaisesRegex(VerificationError, "Encrypted bundles cannot include plaintext transcripts"):
                verify_export(root)

            manifest["encryptedBundle"] = False
            manifest["segments"][0]["encrypted"] = False
            save_manifest()
            (transcript_root / "segment-000001.srt").write_text("tampered", encoding="utf-8")
            with self.assertRaisesRegex(VerificationError, "Byte count mismatch|SHA-256 mismatch"):
                verify_export(root)

    def test_accepts_manifest_and_rechecks_every_exported_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            audio_path = root / "sessions" / "sample-session" / "segment-000001.aac"
            m4a_path = root / "sessions" / "sample-session" / "segment-000001.m4a"
            audio_path.parent.mkdir(parents=True)
            audio_path.write_bytes(b"portable audio bytes")
            m4a_path.write_bytes(b"optional m4a copy")
            audio_hash = hashlib.sha256(audio_path.read_bytes()).hexdigest()
            m4a_hash = hashlib.sha256(m4a_path.read_bytes()).hexdigest()
            manifest = {
                "schemaVersion": 1,
                "createdWallTimeMillis": 100,
                "encryptedBundle": False,
                "m4aCopiesIncluded": True,
                "files": [
                    {
                        "path": "sessions/sample-session/segment-000001.aac",
                        "byteCount": audio_path.stat().st_size,
                        "sha256": audio_hash,
                    },
                    {
                        "path": "sessions/sample-session/segment-000001.m4a",
                        "byteCount": m4a_path.stat().st_size,
                        "sha256": m4a_hash,
                    },
                ],
                "segments": [
                    {
                        "sessionId": "sample-session",
                        "segmentIndex": 1,
                        "path": "sessions/sample-session/segment-000001.aac",
                        "encrypted": False,
                        "m4aPath": "sessions/sample-session/segment-000001.m4a",
                    }
                ],
                "gaps": [],
            }
            manifest_bytes = json.dumps(manifest).encode("utf-8")
            manifest_path = root / "manifest.json"
            manifest_path.write_bytes(manifest_bytes)
            manifest_hash = hashlib.sha256(manifest_bytes).hexdigest()
            (root / "manifest.sha256").write_text(
                f"{manifest_hash}  manifest.json\n",
                encoding="ascii",
            )

            verified = verify_export(root)

            self.assertEqual(1, len(verified["segments"]))

            audio_path.write_bytes(b"tampered audio bytes")
            with self.assertRaisesRegex(VerificationError, "SHA-256 mismatch"):
                verify_export(root)

    def test_rejects_m4a_path_not_listed_as_verified_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            audio_path = root / "segment.aac"
            audio_path.write_bytes(b"audio")
            audio_hash = hashlib.sha256(audio_path.read_bytes()).hexdigest()
            manifest = {
                "schemaVersion": 1,
                "encryptedBundle": False,
                "m4aCopiesIncluded": True,
                "files": [
                    {
                        "path": "segment.aac",
                        "byteCount": audio_path.stat().st_size,
                        "sha256": audio_hash,
                    }
                ],
                "segments": [
                    {
                        "sessionId": "sample-session",
                        "segmentIndex": 1,
                        "path": "segment.aac",
                        "m4aPath": "missing.m4a",
                        "encrypted": False,
                    }
                ],
                "gaps": [],
            }
            manifest_bytes = json.dumps(manifest).encode("utf-8")
            (root / "manifest.json").write_bytes(manifest_bytes)
            (root / "manifest.sha256").write_text(
                f"{hashlib.sha256(manifest_bytes).hexdigest()}  manifest.json\n",
                encoding="ascii",
            )

            with self.assertRaisesRegex(VerificationError, "M4A copy path"):
                verify_export(root)

    def test_rejects_path_traversal_even_with_valid_manifest_checksum(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            manifest = {
                "schemaVersion": 1,
                "encryptedBundle": False,
                "files": [{"path": "../outside.aac", "byteCount": 0, "sha256": "0" * 64}],
                "segments": [
                    {
                        "sessionId": "sample-session",
                        "segmentIndex": 1,
                        "path": "../outside.aac",
                        "encrypted": False,
                    }
                ],
                "gaps": [],
            }
            manifest_bytes = json.dumps(manifest).encode("utf-8")
            (root / "manifest.json").write_bytes(manifest_bytes)
            (root / "manifest.sha256").write_text(
                f"{hashlib.sha256(manifest_bytes).hexdigest()}  manifest.json\n",
                encoding="ascii",
            )

            with self.assertRaisesRegex(VerificationError, "Invalid export path|Unsafe export path"):
                verify_export(root)

    def test_passphrase_authenticates_encrypted_bundle_when_tink_is_installed(self):
        try:
            import tink
            from cryptography.hazmat.primitives.ciphers.aead import AESGCM
            from tink import secret_key_access, streaming_aead
        except ImportError:
            self.skipTest("Optional Tink/cryptography test dependencies are not installed.")

        streaming_aead.register()
        handle = tink.new_keyset_handle(
            streaming_aead.streaming_aead_key_templates.AES256_GCM_HKDF_4KB
        )
        keyset = tink.json_proto_keyset_format.serialize(handle, secret_key_access.TOKEN)
        primitive = handle.primitive(streaming_aead.StreamingAead)
        session_id = "encrypted-session"
        file_name = "segment-000001.aac.ev"
        associated_data = f"com.echovault:segment:v1:{session_id}:{file_name}".encode()
        class NonClosingBytesIO(io.BytesIO):
            def close(self):
                self.flush()

        ciphertext = NonClosingBytesIO()
        with primitive.new_encrypting_stream(ciphertext, associated_data) as encrypted:
            encrypted.write(b"synthetic authenticated audio")

        passphrase = "unit test recovery phrase"
        salt = b"0123456789abcdef"
        key = hashlib.scrypt(
            passphrase.encode(),
            salt=salt,
            n=32768,
            r=8,
            p=1,
            dklen=32,
            maxmem=128 * 1024 * 1024,
        )
        iv = b"abcdefghijkl"
        wrapped_keyset = iv + AESGCM(key).encrypt(iv, keyset.encode(), KEYSET_PASSPHRASE_AAD)
        envelope = {
            "schemaVersion": 1,
            "scryptN": 32768,
            "scryptR": 8,
            "scryptP": 1,
            "salt": base64.b64encode(salt).decode().rstrip("="),
            "passphraseWrappedKeyset": base64.b64encode(wrapped_keyset).decode().rstrip("="),
            "deviceWrappedKeyset": "unused-in-verifier",
        }

        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            audio_path = root / "sessions" / session_id / file_name
            key_path = root / "keys" / "recording-keyset.json"
            audio_path.parent.mkdir(parents=True)
            key_path.parent.mkdir(parents=True)
            audio_path.write_bytes(ciphertext.getvalue())
            key_path.write_text(json.dumps(envelope), encoding="utf-8")
            records = []
            for relative_path, file_path in (
                (f"sessions/{session_id}/{file_name}", audio_path),
                ("keys/recording-keyset.json", key_path),
            ):
                contents = file_path.read_bytes()
                records.append(
                    {
                        "path": relative_path,
                        "byteCount": len(contents),
                        "sha256": hashlib.sha256(contents).hexdigest(),
                    }
                )
            manifest = {
                "schemaVersion": 1,
                "createdWallTimeMillis": 1,
                "encryptedBundle": True,
                "files": records,
                "segments": [
                    {
                        "sessionId": session_id,
                        "segmentIndex": 1,
                        "path": records[0]["path"],
                        "encrypted": True,
                    }
                ],
                "gaps": [],
            }
            manifest_bytes = json.dumps(manifest).encode()
            (root / "manifest.json").write_bytes(manifest_bytes)
            (root / "manifest.sha256").write_text(
                f"{hashlib.sha256(manifest_bytes).hexdigest()}  manifest.json\n",
                encoding="ascii",
            )

            checked_manifest = verify_export(root)

            self.assertEqual(1, verify_encrypted_segments(root, checked_manifest, passphrase))


if __name__ == "__main__":
    unittest.main()
