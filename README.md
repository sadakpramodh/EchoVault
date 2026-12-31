# EchoVault

EchoVault is a local-first personal AI memory project. The current Android app is an engineering build with user-started offline capture, encrypted segment storage and recovery, playback, verified export, consent onboarding, optional app lock, on-device transcription from user-imported speech models, and local activity insights. The app does not download models or contact an AI service.

See [the MVP and architecture document](docs/echovault-mvp-architecture.md) for product principles, scope, and proposed architecture.

## Requirements

- JDK 17
- Android SDK Platform 37.1 and Android Build Tools 36.0.0
- Android Studio or an Android SDK installation

The confirmed minimum is Android 8.0 (API 26). API 26–28 use frame-clock accounting for interruption gaps because Android does not expose `isClientSilenced()` there; optional call-state monitoring uses `PhoneStateListener` only if `READ_PHONE_STATE` is already granted. The app requests notification permission only on Android 13 (API 33) and later.

Set `ANDROID_HOME` or `ANDROID_SDK_ROOT` to your SDK location, or create an untracked `local.properties` containing `sdk.dir=<absolute SDK path>`. Do not commit `local.properties`.

## Build and lint

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

On macOS or Linux:

```sh
bash ./gradlew :app:assembleDebug :app:lintDebug
```

The Gradle wrapper downloads the pinned Gradle distribution on first use. To install the debug app on a connected device or emulator, run `.\gradlew.bat :app:installDebug` on Windows or `bash ./gradlew :app:installDebug` on macOS/Linux.

## Current scope

### UI and navigation

- The app uses stable Jetpack Compose Material 3 1.5.0 through Compose BOM 2026.12.00, with wallpaper-based dynamic color on Android 12+ and a custom light/dark fallback palette.
- Navigation Compose 2.10.2 supplies animated destinations and predictive system back. Record, Library, Transcripts, and Insights are top-level pages available from the bottom navigation. Navigation motion follows Android's system animator setting and switches to immediate transitions when animations are disabled.
- Recording renders a live, bounded amplitude trace from the PCM capture path. Per-segment peak envelopes are stored in encrypted sidecars; playback supports waveform seek and marks known gaps. Older recordings without an envelope show an explicit placeholder instead of decoding the audio to synthesize one.
- Segment swipe-to-delete opens the existing confirmation flow; audio is never removed by a gesture alone.

### M1–M5 capture, storage, recovery, and library

- Start only from the visible app after microphone and notification permission checks; Android's foreground-service notification provides persistent Pause/Resume and Stop controls.
- Capture uses 16 kHz mono PCM input and AAC-LC at 32 kbps in raw ADTS (`.aac`) segments, targeting five minutes per segment. Rotation occurs at encoded AAC frame boundaries without restarting the microphone; these defaults still require device and speech-quality validation.
- Recordings are written under app-private `files/sessions/<session-id>/`. Each segment is streamed to a `.part` file, periodically flushed and synced, then atomically finalized with a JSON sidecar containing timing, frame count, size, and SHA-256. Silence is retained; there is no voice-activity suppression.
- A SQLCipher-encrypted Room database indexes sessions, segments, gaps, and transcripts. Session/segment metadata and sidecars rebuild the recording catalog; a legacy plaintext Room catalog is preserved until that rebuild succeeds, then removed. Android 10+ audio-silencing reports and frame-clock drift are recorded as gaps; on API 26–28, frame-clock accounting is the available interruption signal. Optional call-state gap detection is active only when Android phone-state permission is already granted, using the platform callback on API 31+ and `PhoneStateListener` on API 26–30. Microphone permission revocation and capture failures are surfaced and recorded.
- The recorder shows estimated session coverage and recent gaps. Coverage includes deliberate pauses. Available storage is checked periodically: warn at 256 MiB and stop cleanly at 64 MiB; these thresholds are provisional engineering defaults.
- Audio segments and session, segment, and gap sidecars are encrypted with Tink Streaming AEAD. The data key is wrapped by an Android Keystore key and by a required recovery passphrase (scrypt-derived AES-GCM key). After an interrupted write, startup recovery preserves complete authenticated chunks and complete ADTS frames, records the killed interval, and marks the session as needing recovery.
- The library browses recordings by local day/hour/session, shows known gaps, and plays encrypted ADTS segments through Media3. Playback supports seek, speed toggle, and encrypted bookmarks. Day cards show recording duration, transcript coverage, and archive state; day exports can be packaged as one verified ZIP. Individual, multi-select, whole-day, and chosen date-range deletions require confirmation and warn that EchoVault has not exported the audio.
- Retention defaults to keeping everything. If the user opts into a day limit, WorkManager sends a reminder when notifications are available and waits at least 24 hours after the reminder before deleting stopped sessions. Active or recovery-needed sessions are never deleted. Deletion stages files and metadata together and retries cleanup after interruption.

### M6 verified export

- From a session, day, or selected date range, choose a SAF destination and export original raw ADTS AAC segments. Decrypted AAC is the default; an encrypted bundle is optional and includes the passphrase-wrapped recording keyset. Decrypted exports can optionally include additional `.m4a` copies, muxed from the original AAC frames without re-encoding; these plaintext copies are not included in encrypted bundles.
- Every exported file is read back and checked for byte count and SHA-256. `manifest.json` records sessions, segment timing, known gaps, file hashes, and any explicitly included transcripts; `manifest.sha256` independently checks the manifest.
- A decrypted export can optionally include TXT, SRT, and JSON transcript files with language tags, model revision, edit-history count, and quality flags. Telugu exports preserve the original script and add a deterministic romanized form; version-2 transcript JSON is cross-checked while older version-1 exports remain verifiable. Transcript files are plaintext and are never added to encrypted bundles.
- Verify an export on a computer with `python tools/verify/verify.py <export-folder>`. For an encrypted bundle, install the optional pinned dependencies from `tools/verify/requirements.txt` and use `--decrypt`; the tool prompts for the recovery passphrase and authenticates/decrypts each segment without writing plaintext audio.
- EchoVault does not yet import/restore bundles into the app. SAF export, `.m4a` muxing, device-to-computer copying, and physical-device read-back are not yet validated.

### Local insights and scheduled reminders

- Insights calculate recording duration, active days, transcript-derived speech time and word counts, a day-by-hour heatmap, and weekday shape locally from the encrypted catalog. The optional Diary uses extractive summaries on-device; transcript search includes romanized Telugu and opens the matching audio moment. Analytics remain in app-private storage and are excluded from Android backup.
- Daily transcript export is opt-in, writes plaintext transcripts only to a folder explicitly selected through the system folder picker, and never includes audio. The Diagnostics export contains device/app state and permission/storage status only; it excludes audio, transcript text, recording names, and timestamps.
- Storage and privacy settings keep retention, transcript export, diary, and reminder controls collapsed by default, with a one-line status summary and an accessible expand/collapse action for each group.
- A daily reminder uses best-effort WorkManager scheduling, not exact alarms. Its notification has an explicit Start action; no schedule starts capture automatically. Optional reboot/update recovery posts a review notification only. `RECEIVE_BOOT_COMPLETED` is used only for that opt-in prompt.

### M8 on-device transcription

- Users can import supported speech models through Android's file picker after reviewing the model licence. EchoVault validates the required file layout, test-loads the adapter, stores model files privately, and records per-file SHA-256 and size. Imported files are trusted as supplied by the user; EchoVault does not fetch or update models.
- Library actions support manual transcription and status/retry/cancel. Automatic transcription can be Off, While charging, or Anytime; it processes only finalized recordings and offers to backfill when enabled. WorkManager applies battery/charging constraints and retries severe thermal conditions.
- Decoded audio, original-script transcripts, derived romanized Telugu display/search text, checkpoints, revisions, and search index remain on-device. Telugu transcription still uses the catalogued CTC model and greedy CTC decoding; romanization does not improve ASR accuracy. Model compatibility and real-world performance still require physical-device verification; no accuracy or performance claims are made.

### M7 onboarding and hardening

- First launch shows a local-recording, recovery-passphrase, and consent notice. Microphone and notification permissions are still requested only when the user taps Start.
- The Diagnostics screen reports platform and permission state, capture service state, available app storage, recovery-key presence, and battery-optimization status. It does not include audio, transcripts, recording names, or timestamps.
- An optional app lock supports a salted scrypt PIN and Android strong biometric/device-credential authentication, with a short lockout after repeated incorrect PIN attempts. It locks the app UI after leaving the foreground; it is not a substitute for device security or at-rest encryption.
- An OEM battery checklist explains settings that can affect long-running capture. EchoVault does not request battery exemptions or start capture automatically.

### Engineering limits

- This remains an engineering build. Legacy plaintext audio is not migrated. Clearing app data or losing the device can make encrypted recordings inaccessible. There is no in-app bundle restore. The transcription implementation and model import path have not yet been validated on a physical device; the debug benchmark status screen does not claim model accuracy or performance. WorkManager is best effort and cannot guarantee reminder or export timing. Do not rely on this build as the only copy of important audio.
- Physical-device endurance, real crash recovery/playback, SAF export and copy verification, biometric/device credential behavior, call/interference behavior, threshold suitability, codec quality, Keystore behavior, passphrase KDF performance, and OEM power behavior remain unverified. Treat the five-minute AAC segment target and storage thresholds as provisional.
