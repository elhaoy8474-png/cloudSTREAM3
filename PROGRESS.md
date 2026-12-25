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

## Regression tests added

- [x] HLS media and map byte-range parsing: explicit offsets, implicit offsets, resource-specific offsets, malformed/overflow values, attribute order.
- [x] HLS ranged segment transfer: asserts exact `Range` request and rejects a mismatched `Content-Range` using MockWebServer.
- [x] Provider health states: healthy latency tracking, repeated-failure unavailable state, recovery on success, degraded rolling outcomes, and unknown providers.
- [x] Existing HTTP range and HLS playlist fingerprint tests remain in place.

## Verification

- [ ] GitHub Actions full workflow — pending for the latest commit on this branch.
- [ ] APK artifact — pending successful CI.
- [ ] Device/emulator smoke test — needs device testing.

## Remaining / explicitly not claimed

- [x] HLS `EXT-X-BYTERANGE` now parses explicit and implicit offsets per resolved resource; `EXT-X-MAP:BYTERANGE` is parsed too. Media and init-map requests send `Range`, require HTTP 206 with a matching `Content-Range`, and verify the actual body length before appending.
- [x] Extracted HLS playlist parsing (`DownloadHlsPlaylist.kt`), HLS segment transfer/decryption (`HlsSegmentFetcher.kt`), HTTP/HLS resume protocol rules (`DownloadProtocol.kt`), while retaining the existing per-download blocking-call registry (`DownloadCalls.kt`) as a separate collaborator. The service remains the queue/lifecycle/storage/notification orchestrator; direct-transfer and notification extraction are intentionally not mixed into this protocol refactor.
- [x] Added process-local provider health tracking for successful calls, failures, consecutive failures, recent failure ratio, and latency. Engine home/search/load calls feed it; the source picker shows Healthy / Slow or failing / Temporarily unavailable. No provider URLs, queries, headers, or user data are sent or persisted.
- [ ] Player recovery remains follow-on scope; it was not in the three remaining items requested in this continuation.
- [ ] No device is attached to this workflow; runtime verification on a physical phone remains required.

## Safety

No commits or writes were made to `main`.
