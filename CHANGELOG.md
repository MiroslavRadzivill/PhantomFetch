# Changelog

## v4.1.1
- Fixed opaque UUID/hash extensionless filenames (e.g. GitHub Releases / S3 / CDN redirects such as `objects.githubusercontent.com/.../<uuid>`):
  - `FilenameSanitizer` now parses RFC 6266 `Content-Disposition` (`filename*=` / `filename=`), signed URL query parameters (`response-content-disposition`, `filename`, etc.), and original redirect URL paths before falling back to CDN path tails.
  - `ChromeInterceptPolicy` & `ChromeHookSpike` resolve real filenames before showing the dialog and avoid locking opaque fallback IDs into the handoff bundle.
  - `AdaptiveDownloader.probeServer` reads `Content-Disposition` headers and updates `fileName` / `subDir` / `mimeType`.
  - `Aria2Engine` enables `content-disposition-default-utf8=true` and omits `out=` when `task.fileName` looks like an opaque UUID/hash so aria2 honors server headers natively.
  - `DownloadService` sniffs magic bytes (`zip`, `apk`, `pdf`, `7z`, `rar`, `gz`, `png`, `jpg`, `webp`, `mp4`, `mkv`, `ogg`, `flac`, `mp3`, `torrent`) for extensionless `application/octet-stream` files and fixes `mimeType` / `subDir`.

## v4.1.0
- Added configurable save folder mode (`Default`, flat `Download/`, or `Custom` SAF folder / `Download/` subfolder) across 9 locales.

## v2.0.0 (Pass 1)
- Initial PhantomFetch v2 core, LSPosed `DownloadProvider.insert` hook, `FetchBridgeProvider`, Room chunk resume, adaptive ramp-up (`4 -> 8 -> 16`) with work-stealing and `429`/`503` backoff, Hot-swap URL check, `statvfs` reserve, `Media3 Mp4Muxer`, `MediaStore` publication (`IS_PENDING=1 -> 0`, `DATE_TAKEN`), file host resolvers (Drive, Yandex.Disk, Pixeldrain, MediaFire), direct video extractors (TikTok, X, Rutube, VK, Likee), QS tile, 10-min pause, tuned Glass UI, and unit tests.
