# Cloud3 Download Stability Mission

Branch: `fix/cloud3-download-stability-mission`
Base: `fix/downloads-survive-network-drop`
Main branch: untouched.

## Implemented

- [x] Foreground-service dataSync timeout now cancels each download's OkHttp calls before cancelling worker jobs, waits up to 2.5 seconds for workers to unwind, then persists queued state and stops the service.
- [x] Direct HTTP resume validates the returned `Content-Range` start and body length before appending.
- [x] Multi-connection range downloads validate exact requested start/end and response body length before accepting a staged piece.
- [x] Range probing requires a valid `bytes 0-0/total` response instead of trusting `Accept-Ranges` alone.
- [x] HLS resume identity now uses SHA-256 over ordered segment URLs, per-segment key/IV descriptors, media sequence, and initialization-map URL.
- [x] HLS `METHOD=NONE` clears encryption state; unsupported methods remain rejected.
- [x] Added regression tests for malformed/mismatched Content-Range and HLS identity changes.
- [x] Extracted pure HTTP/HLS protocol validation into `DownloadProtocol.kt` so the rules are independently testable.
- [x] CI now runs for `fix/**` branches and includes debug assemble, unit tests, lint, library JVM tests, Mihon compatibility tests, and release APK assembly.

## Verification

- [ ] GitHub Actions full workflow — pending for this branch.
- [ ] APK artifact — pending successful CI.
- [ ] Device/emulator smoke test — needs device testing.

## Remaining / explicitly not claimed

- [ ] HLS `EXT-X-BYTERANGE` support was not changed in this pass; playlists that depend on byte ranges still need dedicated parser/downloader handling and tests.
- [ ] `DownloadService.kt` decomposition into smaller collaborators was deferred to avoid a broad structural refactor in the same reliability patch.
- [ ] Provider health monitoring and player recovery are follow-on scope, not part of the download stability fixes in this branch.
- [ ] No device is attached to this workflow; runtime verification on a physical phone remains required.

## Safety

No commits or writes were made to `main`.
