# Changelog

## v2.0.0 (Pass 1)
- Initial PhantomFetch v2 core, LSPosed `DownloadProvider.insert` hook, `FetchBridgeProvider`, Room chunk resume, adaptive ramp-up (`4 -> 8 -> 16`) with work-stealing and `429`/`503` backoff, Hot-swap URL check, `statvfs` reserve, `Media3 Mp4Muxer`, `MediaStore` publication (`IS_PENDING=1 -> 0`, `DATE_TAKEN`), file host resolvers (Drive, Yandex.Disk, Pixeldrain, MediaFire), direct video extractors (TikTok, X, Rutube, VK, Likee), QS tile, 10-min pause, tuned Glass UI, and unit tests.
