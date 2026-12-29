# EchoVault MVP and Architecture

**Status:** Product principles and the decisions below are confirmed. Performance targets and other implementation details remain proposals pending validation.

## Product intent

EchoVault is a local-first personal AI memory system. Its first milestone is dependable continuous audio capture on Android, with original recordings under the user's control. The product should be useful for capture without an AI service, a network connection, or a mandatory subscription.

### Product principles

- **Capture first:** recording and recovery must not depend on transcription, an AI model, a server, or internet access.
- **Preserve the source:** keep original audio as the durable source of truth. Transcripts, summaries, and indexes are derived data and must not silently replace it.
- **User control and ownership:** make recording state visible and let users pause, resume, export, and delete their data.
- **Language-inclusive:** plan for Telugu, Hindi, English, and code-switching. Recognition quality and language-specific behavior need validation before being promised.
- **Choice of processing:** support optional local, self-hosted, or bring-your-own-key (BYOK) AI paths; do not make cloud processing compulsory.
- **Recoverability:** make interruptions and missing intervals detectable, and make backup integrity independently verifiable.

### Confirmed implementation decisions

- Support Android 8.0 (API 26) and later. On API 26–28, use monotonic frame accounting to identify possible capture gaps because `AudioRecordingConfiguration.isClientSilenced()` is unavailable. Use `PhoneStateListener` for optional call-state monitoring on API 26–30 and `TelephonyCallback` on API 31+, only when `READ_PHONE_STATE` is already granted. Request `POST_NOTIFICATIONS` only on API 33+.
- Keep raw ADTS AAC as the on-device source recording. At export, decrypted AAC remains the default and users may optionally request additional `.m4a` copies; the copies package the same AAC frames without re-encoding and do not replace the source.
- Keep encrypted-bundle export as an option. `.m4a` copies contain decrypted audio and are therefore available only with decrypted exports, not encrypted bundles.
- Use stable Material 3 Compose for the app UI, with dynamic color where supported, a light/dark fallback palette, predictive back, and swipe navigation between the recorder and library.
- Keep navigation transitions short and honor Android's system animator setting by disabling app-driven navigation motion when animations are turned off.
- Derive live waveform samples from captured PCM without blocking the recorder. Persist a compact amplitude envelope in the encrypted segment sidecar for playback; recordings without an envelope may show a placeholder rather than requiring audio decoding.

## MVP scope

### In scope

- An Android app that starts, pauses, resumes, and stops audio capture with clear user feedback.
- Local recording that remains available with network access disabled and with AI components unavailable.
- Durable, organized storage of original audio plus enough metadata to identify recording sessions, segments, and interruptions.
- Recovery after process termination or device interruption, without presenting an incomplete recording as complete.
- A user-accessible way to inspect recording status and gaps, and to export the original recordings.
- A documented approach for protecting recordings at rest and for verifying exported or backed-up copies.

### Out of scope for this milestone

- Requiring transcription, semantic search, summaries, or an AI server for recording to work.
- Making a particular transcription model, AI provider, cloud service, or subscription part of the product contract.
- Treating recognition across all supported languages or code-switching as solved before evaluation.
- A polished knowledge assistant or broad integrations beyond what is needed to prove safe capture, ownership, and recovery.

## Proposed architecture

Keep capture and data integrity as a small, independently testable core. The following is a logical separation, not a finalized language or framework decision.

| Component | Responsibility |
|---|---|
| Android capture service | Own microphone lifecycle, explicit recording state, and platform-required background execution/notification. Must not call remote services. |
| Segment writer | Persist audio in bounded, recoverable units; finalize each unit atomically where practical and record its time range and status. |
| Local catalog | Track sessions, segment boundaries, interruptions, app/device events useful for recovery, and derived-data references. |
| Recovery and integrity checker | Reconcile unfinished writes after restart, identify missing or corrupt intervals, and report gaps instead of implying uninterrupted capture. |
| Data protection and export | Apply the selected at-rest protection, support user-initiated export, and verify copied data against a manifest or checksums. |
| Optional processing adapters | Later consumers of preserved audio for transcription, indexing, and AI. Keep provider credentials and network behavior outside the capture path. |

**Proposed flow:** microphone → capture service → segment writer → local catalog and integrity metadata → user-controlled export. Optional processing reads from preserved recordings and stores results separately.

The engineering build uses Kotlin/Compose, Room, and raw ADTS AAC. These implementation choices do not settle long-term codec, audio-quality, segment-duration, power-use, or recovery targets; validate those on supported devices.

## Recording reliability requirements

These are acceptance requirements for the MVP; implementation thresholds and device coverage still need to be specified.

1. **Offline independence:** after required Android permissions and setup, recording can start, continue, pause, resume, and stop with airplane mode enabled and with any AI/server endpoint unavailable.
2. **Truthful state:** the UI distinguishes recording, paused, stopped, finalizing, and recovery-needed states. A missing or unconfirmed interval is visible as a gap; it is never represented as captured audio.
3. **Crash recovery:** after forced process termination during capture or finalization, already finalized audio remains readable, unfinished data is reconciled or marked incomplete, and the user can resume or export recovered data.
4. **Bounded loss:** segmenting limits the amount of in-flight audio exposed to a crash. The segment duration and acceptable worst-case loss window are open decisions that must be agreed and measured on target devices.
5. **Integrity:** each finalized segment is checked for readability and associated with session/time metadata. Export includes a manifest sufficient to identify missing segments and verify copied bytes.
6. **Long-running capture:** test extended recording, storage exhaustion, low-power conditions, permission revocation, app/device restart, and Android background restrictions. Surface any stop or interruption promptly and retain the last known-good segments.
7. **Original preservation:** processing, re-encoding, or deletion of derived data cannot silently alter the original recording. Any destructive source deletion is explicit and user-initiated.

Before release, run repeatable interruption tests at segment write/finalization boundaries and compare source and exported segment manifests and checksums. Define supported Android versions/devices, acceptable interruption loss, battery/storage budgets, and recording-duration targets before treating reliability as demonstrated.

## Data ownership, privacy, and backup

- Keep capture local by default. Do not transmit audio or require cloud accounts to record.
- Make recording status and microphone permission behavior clear. Request only permissions needed for the selected capture behavior.
- Encrypt recordings and sensitive metadata at rest; select key storage, recovery, and user-loss behavior before implementation. Do not imply that encryption protects data if keys are unavailable or backups are unencrypted.
- Keep export user-initiated and portable. Include a manifest and checksums so the user can verify a copy without trusting EchoVault's UI.
- Treat backups as separate copies: document whether and how they are encrypted, how restore is tested, and how users can detect an incomplete backup. “Backup complete” should mean verification succeeded, not merely that a copy operation was attempted.
- Separate retention and deletion rules for original audio, derived transcripts, indexes, and backups. Exact defaults and deletion semantics remain open.

## Later phases

1. Evaluate transcription for Telugu, Hindi, English, and code-switching, with explicit quality and privacy trade-offs.
2. Add optional local, self-hosted, or BYOK processing through replaceable adapters; preserve offline capture when these paths fail.
3. Build search, summaries, and other memory experiences on top of user-owned source recordings and derived data.

These phases depend on capture reliability and on user choices about retention, processing, and backup; they are not MVP commitments.

## Open decisions and risks

- What does “continuous” mean operationally: user-started long sessions, scheduled capture, or another explicit mode? Which Android device classes should be qualified beyond the confirmed API 26 minimum?
- What recording indicator, foreground-service behavior, pause controls, and permission flow best satisfy user expectations and Android platform rules?
- Does raw ADTS AAC at the current engineering settings meet intelligibility, storage, battery, and bounded-loss needs? Validate the five-minute segment target and 32 kbps setting; optional `.m4a` export is a copy, not a source-format change.
- What is the acceptable crash-loss window, and how should clock changes, time zones, and uncertain segment timestamps appear in the gap record?
- What are default retention and deletion behavior, including deletion from exported copies and backups?
- Which encryption/key-recovery design balances device security with a user's ability to restore data?
- Which backup destinations and verification/restore procedures are in the first release?
- What measured targets define acceptable battery use, storage growth, startup latency, and long-session stability?
- What consent, notice, and local legal requirements apply to recording in the intended use contexts?
- Which language/audio datasets and evaluation criteria are appropriate before making recognition-quality claims?
