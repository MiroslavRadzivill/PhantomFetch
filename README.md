# PhantomFetch

[![Latest Release](https://img.shields.io/github/v/release/MiroslavRadzivill/PhantomFetch?style=flat-square)](https://github.com/MiroslavRadzivill/PhantomFetch/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg?style=flat-square)](LICENSE)
[![Get it on Obtainium](https://img.shields.io/badge/Obtainium-Auto--Updates-7B5CFA?style=flat-square&logo=android&logoColor=white)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/MiroslavRadzivill/PhantomFetch)

Modern Android download manager & fail-open **LSPosed `DownloadProvider` interceptor** (`libxposed` API 102) with multi-threaded chunked downloads, HLS/DASH, optional embedded **aria2-next** (BitTorrent / magnet / SFTP / eD2k), and optional **yt-dlp + FFmpeg**.

> **[English](#english) · [Русский](#русский)**

---

## English

### Which APK Should I Download?

Every build shares the same `applicationId` (`com.neuromaniac.phantomfetch`) and signing certificate, so you can switch variants **in-place without losing history, queue, or settings**.

| Variant | Approx. Size | Multi-thread HTTP & HLS | Direct extractors (TikTok, X, VK, Rutube, Likee) | `aria2-next` (magnet, `.torrent`, SFTP, eD2k) | `yt-dlp` + FFmpeg (1000+ sites) | ABI | Best for |
| --- | --- | :---: | :---: | :---: | :---: | :---: | --- |
| **`lite`** | ~13 MB | ✅ | ✅ | — | — *(in-app upgrade to `full`)* | universal | Lightest everyday download manager & interceptor |
| **`aria2`** | ~22 MB | ✅ | ✅ | ✅ | — *(in-app upgrade to `max`)* | `arm64-v8a` | Torrents, magnet links, SFTP, eD2k without Python bloat |
| **`full`** | ~68 MB | ✅ | ✅ | — | ✅ *(in-app Stable/Nightly update)* | `arm64-v8a` | YouTube, Instagram, Reddit, private/fallback videos |
| **`max`** | ~77 MB | ✅ | ✅ | ✅ | ✅ *(in-app Stable/Nightly update)* | `arm64-v8a` | Everything in one APK (`aria2-next` + `yt-dlp` + FFmpeg) |

### Optional In-App `yt-dlp` Download & Update

On Android 14–16 (`targetSdk 36`), executing downloaded native binaries (Python/FFmpeg) from writable `/data/data` violates W^X/SELinux policies. Instead, PhantomFetch keeps things clean and verifiable:

- **In `lite` / `aria2`:** open **Settings → Engine & yt-dlp** (or tap **Download yt-dlp** right on the Share error card) to fetch the matching signed APK (`lite → full`, `aria2 → max`) from GitHub Releases, verify its **SHA-256** checksum against `SHA256SUMS`, and launch the Android package installer in-place.
- **In `full` / `max`:** update `yt-dlp` (pure Python `.pyz`) in-place via **Stable** or **Nightly** buttons directly in **Settings** or **Diagnostics**, with automatic `AndroidCAStore` certificate bundle sync.

### Key Features

- **Zero-per-app-scope LSPosed intercept:** single `libxposed` API 102 hook on `com.android.providers.downloads.DownloadProvider.insert(Uri, ContentValues)` — tested on Android 16 / HyperOS 3.
  - Strict fail-open contract: never returns `null`, zero network I/O inside `insert()`, self-recursion guard, 10-minute pause toggle, and Quick Settings tile.
  - Optional Chrome intercept & completed-download history adoption, plus optional 10-second clipboard prompt.
  - IPC via `FetchBridgeProvider` (`Binder.clearCallingIdentity()`), bypassing HyperOS BAL restrictions.
- **Adaptive multi-thread engine:** `statvfs` + 512 MB reserve, Room-persisted chunks, `4 → 8 → 16` ramp-up, per-domain HTTP `429`/`503` backoff, midpoint work-stealing, Hot-swap URL verification (`Content-Length` + `ETag` / first 64 KB SHA-256).
- **Direct file hosts & video extractors (no Python needed):**
  - File hosts: Google Drive, Yandex.Disk, Pixeldrain, MediaFire.
  - Video platforms: TikTok, X/Twitter, VK/VK Video, Likee, and **Rutube** (`/video/`, `/shorts/`, `/play/embed/`, `/video/private/<id>/?p=...`, redirects, live HLS fallback).
- **HLS & Media:** master playlist variant picker, segment-level resume, `Media3 Mp4Muxer` lossless remux, `MediaStore` publishing (`IS_PENDING=1 → 0`).
- **Smooth UI:** lightweight Glass UI tuned for 120 Hz devices (Obsidian / OLED / Light themes, static bar blur only, zero per-item blur).

### Signing Certificate (SHA-256)

```
CN=Neuromaniac AI
b98bcac70d05e9822a706c5235c61b3e19cf3898ca6504cd556d4bf3085ea103
```

### Build from Source

```bash
bash scripts/build.sh test      # JVM unit tests
bash scripts/build.sh lite      # lite APK
bash scripts/build.sh full      # full APK (with yt-dlp + FFmpeg)
```

For `aria2` and `max`, supply `-Paria2JniLibs=<dir>` built via `scripts/build-aria2-jni.sh` (or run the `Build Aria2` GitHub Actions workflow).

### Credits

- Embedded `aria2-next` 3.1.3 JNI adapted from [DLManagerEnhance](https://github.com/peacegm365/DLManagerEnhance) (MIT).
- `yt-dlp` & FFmpeg integration powered by [youtubedl-android](https://github.com/yausername/youtubedl-android).
- Hook API powered by [libxposed](https://github.com/libxposed/api).
- Chromium cookie/UA extraction (`Cookies` DB snapshot + `v10` AES-128-CBC + `DexProbe`), `POST` navigation guard, multi-browser support (Brave, Cromite, Vivaldi, Kiwi, Thorium, Edge), and WebView download interception adapted from [Najip/DownRoute](https://github.com/Najip/DownRoute) (GPL-3.0).

---

## Русский

### Какую сборку выбрать?

У всех сборок одинаковый `applicationId` (`com.neuromaniac.phantomfetch`) и одна подпись — переходить между вариантами можно **поверх текущей установки без потери истории, очереди и настроек**.

| Сборка | Размер (≈) | Многопоток HTTP и HLS | Прямые экстракторы (TikTok, X, VK, Rutube, Likee) | `aria2-next` (magnet, `.torrent`, SFTP, eD2k) | `yt-dlp` + FFmpeg (1000+ сайтов) | ABI | Для кого |
| --- | :---: | :---: | :---: | :---: | :---: | :---: | --- |
| **`lite`** | ~13 МБ | ✅ | ✅ | — | — *(обновление до `full` из приложения)* | universal | Самый лёгкий менеджер загрузок и перехватчик |
| **`aria2`** | ~22 МБ | ✅ | ✅ | ✅ | — *(обновление до `max` из приложения)* | `arm64-v8a` | Торренты, magnet, SFTP, eD2k без Python |
| **`full`** | ~68 МБ | ✅ | ✅ | — | ✅ *(Stable/Nightly из приложения)* | `arm64-v8a` | YouTube, Instagram, Reddit и любые сложные видео |
| **`max`** | ~77 МБ | ✅ | ✅ | ✅ | ✅ *(Stable/Nightly из приложения)* | `arm64-v8a` | Всё сразу в одном APK (`aria2-next` + `yt-dlp` + FFmpeg) |

### Докачка и обновление `yt-dlp` прямо из приложения

На Android 14–16 (`targetSdk 36`) запрещён запуск скачанных бинарников (Python/FFmpeg) из записываемого каталога `/data/data` (W^X / SELinux). Поэтому реализован безопасный способ:

- **В `lite` / `aria2`:** в разделе **Настройки → Движок и yt-dlp** (или прямо на карточке ошибки при «Поделиться») есть кнопка загрузки подписанного APK (`lite → full`, `aria2 → max`) с GitHub Releases с проверкой **SHA-256** и установкой поверх текущей версии.
- **В `full` / `max`:** прямо в **Настройках** и **Диагностике** доступны кнопки **Обновить yt-dlp** (**Stable** / **Nightly**), которые обновляют Python-бандл `.pyz` на месте с синхронизацией сертификатов `AndroidCAStore`.

### Что нового в v3.3.0

- Добавлена комбо-сборка **`max`** (`aria2-next` + `yt-dlp` + FFmpeg) с общей архитектурой sourceSets без дублирования кода.
- Исправлена маршрутизация задач `useYtDlp` в сборке `max` (не уходят по ошибке в `aria2`).
- Исправлен прямой парсер **Rutube**: поддержка `/shorts/`, приватных ссылок `/video/private/<id>/?p=...`, мобильного домена `m.rutube.ru`, редиректов, live HLS и заголовков `Referer`/`User-Agent`.
- Добавлены **раздел «Движок и yt-dlp»** в настройках, **переключатель игнорирования SSL для `yt-dlp`**, кнопка **«Докачать yt-dlp»** прямо в окне ошибки `ShareActivity` и обновление **`yt-dlp`** в `DiagnosticsSheet`.
- Добавлена лицензия **GPL-3.0** и автопроверка контрольных сумм SHA-256 при докачке сборки.

### Что нового в v3.5.0

- **Авторизованные загрузки из Chromium:** безопасное извлечение куки (копия `Cookies` SQLite + расшифровка `v10` AES-128-CBC с SHA-256 v24+ и RFC 6265, без инициализации WebView) + сброс pending-куки (`DexProbe`) + reduced `User-Agent`.
- **Защита от перехвата `POST`-форм** (`NavigationHandle.isPost`, LRU 120 с) — ответы на отправку форм остаются в браузере.
- **Мульти-браузерность:** снята привязка только к `com.android.chrome` — добавлена поддержка **Brave, Cromite, Vivaldi, Kiwi, Thorium, Edge** и **WebView-браузеров** (**DuckDuckGo, Via, FOSS Browser**).
- **Чище UX при перехвате:** отложенный `DuplicateDownloadDialogBridge` и подавление `openDownloadsPage(kExternalApp)` во время активного диалога.
- **9 языков UI** (начиная с `v3.4.0`): EN, RU, VI, IN, ZH-rCN, ES, PT-rBR, DE, FR.

### Лицензия и благодарности

GPL-3.0 — см. [LICENSE](LICENSE). Логика извлечения куки Chromium, DEX-сканера сброса pending cookies, `POST`-защиты и WebView-перехвата адаптирована из [Najip/DownRoute](https://github.com/Najip/DownRoute) (GPL-3.0).

---

<p align="center">
  If PhantomFetch is useful to you, please consider leaving a ⭐ on <a href="https://github.com/MiroslavRadzivill/PhantomFetch">this repository</a>!<br>
  Если PhantomFetch оказался полезен — поддержите <a href="https://github.com/MiroslavRadzivill/PhantomFetch">репозиторий звездой ⭐</a>!
</p>
