# Hardening candidate — independent recheck

Base: 41d72ab4e89fa3e1048587d017d157e34f86fc31

This change preserves the existing UI, package ID, encrypted file format and offline libre configuration. It is a review candidate, not a verified release.

## Changes
- Encrypted URI rows cannot enter the ordinary recycle bin; Vault deletion asks for explicit confirmation in the unlocked viewer. Legacy incorrect flags are repaired, and indexing does not overwrite encrypted rows when a source ID is reused.
- Vault views are disposed when locked, active random-access readers are closed, pending auth is cancelled, and encrypted image byte buffers are cleared after decoding. A picker selection waits for reauthentication after the system picker backgrounds the application.
- Import verifies encrypted content by decrypting it to a digest and comparing the original input digest before committing. Existing encrypted files/records are not overwritten; unknown-length sources are counted without a plaintext cache file. Biometric-key wrapping no longer silently falls back to the app key.
- MediaStore restoration checks publication and reads the result back before changing the gallery index. The encrypted source is removed only after a successful index update. Failed filesystem deletions keep the manifest and index entry. Manifest updates are atomic DataStore edits; an unreadable manifest fails closed.
- Private video sharing requires a successfully finalized muxer; failed audio/video track registration or incomplete output fails the operation. This removes container metadata, not necessarily metadata embedded within elementary streams or visible pixels.
- Private still-image sharing produces a clean pixel-only PNG/JPEG (up to 4096 px), preserves alpha and orientation, and refuses known animated sources instead of flattening them silently. On Android 24–27 the private still-image path supports JPEG only; metadata-preserving sharing is unchanged for content URIs. Real-media decode failure no longer substitutes a preview image in editing or sharing.
- Duplicate cleanup moves only byte-identical verified copies to Android's recycle bin; perceptual clusters are suggestions, not proof. Automatic clustering runs off the UI thread.
- Partial permission refresh reconciles revoked selections, and a null provider cursor cannot trigger index deletion.
- Optional native codec compile flags cannot advertise stub implementations; compile switches remain off until actual backends are integrated. Full edition is not a guarantee of native codec support.
- Release gates require both SDK verification tools and cover both ABI splits. CI no longer swallows SDK installation failure.

## Verification
- Python release verifier regressions: run `python3 -m unittest discover -s scripts -p 'test_*.py' -v`.
- Android regressions added for existing reader revocation, duplicate import refusal, biometric-only key access after PIN unlock, and manifest retention on a filesystem deletion failure.
- Local Android build was attempted but Gradle distribution download was blocked by network access. No Android compilation or device behavior has been independently verified yet.
- CI confirmed SDK 37 installation fails (run 52106558565). Candidate compile/target SDK moved to Android 16 (API 36), preserving minSdk 24. Prior CI also encountered Maven Central HTTP 429. SDK 36 CI setup succeeded and app debug compiled (run 52106705019); JDK 17 could not run the existing API 36 Robolectric test. CI now uses JDK 21, runs all requested suites even if one fails, and uploads test XML. Full test/release result pending.

## Remaining release blockers / follow-up
- Device-test import/lock/reopen, biometric expiry, picker reauthentication, restore publication failure, video remux, images with metadata, permission revocation, and deletion. Use disposable test files only.
- Vault and Room are distinct stores: interruption between commits or failure of encrypted cleanup may leave an extra encrypted copy; durable restore/import reconciliation and recovery UI still needed. Sharing intentionally creates a temporary plaintext file for the recipient; no secure physical erase claim is made. Existing plaintext share files may remain until subsequent cache pruning.
- Complete volume-scoped MediaStore identity migration (current ID primary key is not volume-scoped), full-denial cached-index visibility policy, GPS indexing, and scalable similarity indexing require separate changes and migration tests.
- Native AVIF/JXL/LibRaw/FFmpeg implementations are not supplied by this checkout. Do not advertise these as functional. The existing platform decoders remain.
- Review long-running vault operations, persistent PIN retry accounting across process restart, and backup/recovery policy before storing irreplaceable content.
- Do not merge or publish as a production release until CI/device checks succeed.
