# On-device transcription

Transcription is derived from finalized encrypted recordings. It must never run in the capture service or delay recording. Audio remains on-device; all processing is offline after a model has been downloaded. Transcripts are versioned and re-creatable, not replacements for audio.

## Provisional choices

- Schedule automatic work only while charging and when the battery is not low; keep a manual **Transcribe now** action available.
- Primary languages: Telugu, Hindi, and English. IndicConformer 600M multilingual is the provisional Telugu/Hindi candidate; multilingual Whisper is the English baseline and language-identification candidate. Hinglish Whisper is optional. These choices are pending device benchmarks.
- Reserve Indic-Transcribe Flex for a later laptop path; it is not an on-device catalog entry.
- Encrypt the catalog and transcript store with SQLCipher Android v4.22.0 before storing transcript text. The SQLCipher key is derived from the existing Tink keyset; no database key is written separately. The FTS index and revision history are inside that encrypted database.
- Use sherpa-onnx Android AAR v2.0.4 for the debug benchmark dependency. The AAR is fetched from the official GitHub release and SHA-256 checked (`1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`). sherpa-onnx is Apache-2.0; model licenses are independent and must be displayed before download.

The versioned recording catalog is rebuildable from recording sidecars. On the first encrypted-database open, an existing plaintext Room database and its WAL/SHM files are preserved temporarily; only after the catalog has been rebuilt from sidecars are those plaintext files removed. Transcript text is stored only in the SQLCipher database, with revision history and a full-text index in the same encrypted store, and is never written to sidecars.

## Prototype status

- The encrypted catalog now stores timestamped transcript spans, idempotent transcription jobs, and per-chunk checkpoints. Pipeline behavior is exercised with synthetic PCM and a fake recognizer; no fake output is used in production.
- The Transcripts page supports local FTS search, playback through the decrypting data source, waveform seeking, active-span highlighting, manual edits, and restoring a prior revision as a new revision. Queue state is visible, but model selection, manual job creation, and background scheduling are not connected yet.
- Real AAC decoding, VAD, model adapters, and WorkManager constraints remain unimplemented. Model pins have not been generated; do not enable inference until the fetcher produces and the catalog review verifies complete metadata.
- Catalog rebuilds update recording rows without deleting transcript data for unchanged audio. Removed or hash-changed audio invalidates its dependent transcript and queue rows through the database foreign keys.

## Model pin tooling

`tools/models/candidates.json` lists the repository files being evaluated; it contains no trusted pins. Run `python tools/models/fetch_pins.py --candidates tools/models/candidates.json --output tools/models/catalog.pinned.json` from a network that can reach Hugging Face. The script resolves a full commit SHA, records repository licence and gating status, and obtains each file's size and SHA-256 before atomically replacing the output. It rejects missing or abbreviated revisions, missing licences, unaccepted gated repositories, incomplete file metadata, and network failures; HTTP 403 errors explicitly report that the network blocks Hugging Face. Do not hand-edit or treat a catalog as pinned unless the script completes successfully and every field is verified.

## Benchmark status

The debug-only Transcription benchmark screen currently records that no consented test clips are available. Accuracy, model-load time, real-time factor, peak memory, battery drain, and thermal behavior are **not measured**. The model defaults above remain provisional; no accuracy or performance claims should be inferred.

For consented references, save one JSON object per line with `reference` and `hypothesis` string fields, then run:

```text
python tools/transcription/score.py results.jsonl
```

Scoring applies Unicode NFKC normalization and case-folding, ignores punctuation and whitespace, preserves Indic letters/marks, reports aggregate reference-weighted WER and CER, and does not transliterate scripts. Do not include personal or non-consented audio in test sets.
