# On-device transcription

Transcription is derived from finalized encrypted recordings. It must never run in the capture service or delay recording. Audio remains on-device; processing is offline after a model has been imported. Transcripts are versioned and re-creatable, not replacements for audio.

## Provisional choices

- Schedule automatic work only while charging and when the battery is not low; keep a manual **Transcribe now** action available.
- Primary languages: Telugu, Hindi, and English. IndicConformer 600M multilingual is the provisional Telugu/Hindi candidate; multilingual Whisper is the English baseline and language-identification candidate. Hinglish Whisper is optional. These choices are pending device benchmarks.
- Reserve Indic-Transcribe Flex for a later laptop path; it is not an on-device catalog entry.
- Encrypt the catalog and transcript store with SQLCipher Android v4.22.0 before storing transcript text. The SQLCipher key is derived from the existing Tink keyset; no database key is written separately. The FTS index and revision history are inside that encrypted database.
- Use sherpa-onnx Android AAR v2.0.4. The AAR is fetched from the official GitHub release and SHA-256 checked (`1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`). sherpa-onnx is Apache-2.0; model licenses are independent and must be displayed before import.

The versioned recording catalog is rebuildable from recording sidecars. On the first encrypted-database open, an existing plaintext Room database and its WAL/SHM files are preserved temporarily; only after the catalog has been rebuilt from sidecars are those plaintext files removed. Transcript text is stored only in the SQLCipher database, with revision history and a full-text index in the same encrypted store, and is never written to sidecars.

## Implementation status

- The encrypted catalog now stores timestamped transcript spans, idempotent transcription jobs, and per-chunk checkpoints. Pipeline behavior is exercised with synthetic PCM and a fake recognizer; no fake output is used in production.
- The Library provides per-recording status, manual segment/session/day and multi-select enqueue, retry, and cancellation. Auto-transcribe supports Off, While charging (default), and Anytime; enabling it offers a backfill of existing recordings.
- Queue jobs are scheduled with WorkManager and survive process restarts. Automatic jobs require their selected power conditions and a non-low battery; manual jobs bypass the charging requirement but still require a non-low battery. Severe thermal state causes retry with backoff.
- The worker decrypts finalized AAC, decodes/resamples it through MediaCodec, detects speech ranges, verifies the imported model files, and calls the sherpa-onnx adapter. It is separate from the capture service and observes only finalized catalog rows.
- Telugu transcript text remains stored in Telugu script. The Transcripts page derives an offline, deterministic simplified Latin transliteration for display and romanized search; it does not replace the original text.
- The Transcripts page supports local FTS search plus romanized matching, playback through the decrypting data source, waveform seeking, active-span highlighting, manual edits, and restoring a prior revision as a new revision. Queue state, retry, and cancellation are exposed.
- Catalog rebuilds update recording rows without deleting transcript data for unchanged audio. Removed or hash-changed audio invalidates its dependent transcript and queue rows through the database foreign keys.
- Decrypted exports can optionally include verified TXT/SRT/JSON transcripts. Telugu exports retain original-script `text` and add derived `romanizedText` in JSON schema version 2; TXT and SRT present both forms. The verifier remains compatible with version-1 transcript JSON and cross-checks version-2 romanized fields, subtitle timing, and TXT. The manifest records language tags, model revision, revision count, and quality flags. Transcript files are plaintext, so encrypted bundles exclude them.
- Code and local tests do not establish device compatibility, accuracy, real-time factor, memory use, battery drain, or thermal behavior. The capture/transcription concurrency requirement still needs physical-device verification.

## Telugu transcription quality and romanization

The current Telugu model entry is an IndicConformer CTC export and the adapter uses sherpa-onnx's greedy CTC decoding. Although the upstream model family is described as hybrid CTC/RNNT, the catalogued ONNX artifact is CTC-only; changing a decoder flag to RNNT would not be appropriate. This path does not perform language identification or route English spans to another model.

The audio path scales decoded PCM16 samples by `1/32768`, averages channels, and linearly resamples to 16 kHz. Capture itself is 16 kHz mono, so resampling should normally be a no-op; the app does not currently add loudness normalization or an anti-alias low-pass filter. VAD uses a fixed RMS threshold, short padding, and splits long speech runs at 30 seconds without overlap. These settings could contribute to errors on quiet speech, short utterances, hard chunk boundaries, or Telugu-English code-switching, but none has been demonstrated as the cause of an individual inaccurate transcript.

No consented reference set is available, so WER/CER and model comparisons remain unmeasured. Multilingual Whisper is in the catalog and can process Telugu, Hindi, and English with language inference, but importing it may change the preferred model for subsequent jobs; whole-chunk inference is not selective English-span routing. No model-selection or routing change is made by this romanization update. Romanized text is a deterministic, simplified display/search aid, not a linguistic accuracy correction.

## Manual model import

EchoVault does not download models or contact Hugging Face. The bundled catalog describes supported adapters and links to their model pages. The user downloads model files on the phone, selects them through Android's Storage Access Framework, reviews and accepts the listed licence, and imports them into app-private storage. EchoVault checks required file names/layout, available storage, hashes the imported files, and test-loads the adapter before marking a model installed.

Imported files are trusted as supplied by the user; EchoVault does not have pre-published expected checksums for these models. It records each imported file's size and SHA-256 in the installed-model record and associates that provenance with transcripts. If known expected checksums are added to the catalog later, imports must also be checked against those values. Model updates are user-initiated imports; no installed model changes silently.

## Benchmark status

The debug-only Transcription benchmark screen currently records that no consented test clips are available. Accuracy, model-load time, real-time factor, peak memory, battery drain, and thermal behavior are **not measured**. The model defaults above remain provisional; no accuracy or performance claims should be inferred.

For consented references, save one JSON object per line with `reference` and `hypothesis` string fields, then run:

```text
python tools/transcription/score.py results.jsonl
```

Scoring applies Unicode NFKC normalization and case-folding, ignores punctuation and whitespace, preserves Indic letters/marks, reports aggregate reference-weighted WER and CER, and does not transliterate scripts. Do not include personal or non-consented audio in test sets.
