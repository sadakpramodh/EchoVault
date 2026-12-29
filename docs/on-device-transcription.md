# On-device transcription

Transcription is derived from finalized encrypted recordings. It must never run in the capture service or delay recording. Audio remains on-device; all processing is offline after a model has been downloaded. Transcripts are versioned and re-creatable, not replacements for audio.

## Provisional choices

- Schedule automatic work only while charging and when the battery is not low; keep a manual **Transcribe now** action available.
- Primary languages: Telugu, Hindi, and English. IndicConformer 600M multilingual is the provisional Telugu/Hindi candidate; multilingual Whisper is the English baseline and language-identification candidate. Hinglish Whisper is optional. These choices are pending device benchmarks.
- Reserve Indic-Transcribe Flex for a later laptop path; it is not an on-device catalog entry.
- Encrypt the catalog and transcript store with SQLCipher Android v4.22.0 before storing transcript text. The SQLCipher key is derived from the existing Tink keyset; no database key is written separately. The FTS index and revision history are inside that encrypted database.
- Use sherpa-onnx Android AAR v2.0.4 for the debug benchmark dependency. The AAR is fetched from the official GitHub release and SHA-256 checked (`1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`). sherpa-onnx is Apache-2.0; model licenses are independent and must be displayed before download.

The versioned recording catalog is rebuildable from recording sidecars. On the first encrypted-database open, an existing plaintext Room database and its WAL/SHM files are preserved temporarily; only after the catalog has been rebuilt from sidecars are those plaintext files removed. Transcript text is stored only in the SQLCipher database, with revision history and a full-text index in the same encrypted store, and is never written to sidecars.

## Benchmark status

The debug-only Transcription benchmark screen currently records that no consented test clips are available. Accuracy, model-load time, real-time factor, peak memory, battery drain, and thermal behavior are **not measured**. The model defaults above remain provisional; no accuracy or performance claims should be inferred.

For consented references, save one JSON object per line with `reference` and `hypothesis` string fields, then run:

```text
python tools/transcription/score.py results.jsonl
```

Scoring applies Unicode NFKC normalization and case-folding, ignores punctuation and whitespace, preserves Indic letters/marks, reports aggregate reference-weighted WER and CER, and does not transliterate scripts. Do not include personal or non-consented audio in test sets.
