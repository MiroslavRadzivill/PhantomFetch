# PhantomFetch v2

Echeloned Android download manager & LSPosed `DownloadProvider` interceptor (private repository).

## Architecture (Pass 1)
- **Zero-per-app-scope intercept:** single `libxposed` API 102 hook on `com.android.providers.downloads.DownloadProvider.insert(Uri, ContentValues)` (verified on Redmi Note 14 `24117RN76O`, Android 16, HyperOS `OS3.0`, `versionName=25.11.20.102`).
- **Strict fail-open contract:**
  - Never returns `null` (delegates harmless `destination=6` sentinel row with `status=200`).
  - No network I/O inside `insert()`; local-only filtering (`destination`, `Android/data/`, MIME, blacklist, self-recursion guard, 10-min pause).
  - Parses indexed `http_header_0`, `http_header_1`, ... headers plus legacy `cookiedata`/`useragent`/`referer`.
  - IPC via `FetchBridgeProvider` (`Binder.clearCallingIdentity()`), bypassing HyperOS BAL.
- **Engine:**
  - `AdaptiveDownloader`: `statvfs` + 512 MB reserve, Room-persisted chunks, adaptive ramp-up (`4 -> 8 -> 16`), HTTP `429`/`503` per-domain backoff, work-stealing midpoint split, Hot-swap URL verification (`Content-Length` + `ETag` / first 64 KB SHA-256).
  - `HlsDownloader`: master playlist variants & segment-level resume.
  - `MediaMuxerHelper`: `Media3 Mp4Muxer` lossless remux (no MP3 encoding in core).
  - `MediaPublisher`: `MediaStore` (`IS_PENDING=1 -> 0`, `DATE_TAKEN`).
  - Direct resolvers: Google Drive, Yandex.Disk, Pixeldrain, MediaFire.
  - Direct video extractors: TikTok (`__UNIVERSAL_DATA_FOR_REHYDRATION__`), X syndication, Rutube, VK, Likee. *(Telegram is Share-only — MTProto.)*
- **UI (Helio G99 / 120 Hz tuned Glass):** static `Haze` 14dp blur only on top/bottom bars, translucent rim-light cards with zero per-item blur and zero flickering FPS auto-degradation.

## Build
```bash
bash scripts/build.sh test
bash scripts/build.sh release
```

## Optional GitHub Secrets
For automatic CI-signed releases on `v*` tags, add:
- `SIGNING_KEYSTORE_BASE64`
- `SIGNING_STORE_PASSWORD`
- `SIGNING_KEY_ALIAS`
- `SIGNING_KEY_PASSWORD`
