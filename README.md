# IPTV Wiser Pro

Ultra fast, lightweight, free, and open-source IPTV player for Android TV, phones, and tablets. Clean layout, no ads, no paywall, no tracking, no cloud accounts.

Opens in **~0.5 s**, loads **300,000 items in 2.44 s**, and stays **under 60 MB of RAM** on a cheap **1.5 GB TV box**.

[<img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="56">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.iptvwiser.pro%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FEMRD95%2Fiptv-wiser-pro%22%2C%22author%22%3A%22EMRD95%22%2C%22name%22%3A%22IPTV%20Wiser%20Pro%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22-release%5C%5C%5C%5C.apk%24%5C%22%7D%22%7D)

**Downloader (Android TV / Fire TV):** `arm64-v8a` [`5513127`](http://aftv.news/5513127) · `armeabi-v7a` [`6645847`](http://aftv.news/6645847) · `universal` [`2805766`](http://aftv.news/2805766)

## Screenshots

| Home (Android TV) | Live TV (Grouped + EPG + preview) |
|---|---|
| ![Home TV](docs/screenshots/home_tv.jpg) | ![Live TV](docs/screenshots/live_tv.jpg) |

| Movies | Login (QR & 6-digit PIN) |
|---|---|
| ![Movies TV](docs/screenshots/movies_tv.jpg) | ![Login TV](docs/screenshots/login_tv.jpg) |

*Android TV emulator screenshots using a user-supplied playlist (login screenshot shows placeholder credentials). IPTV Wiser Pro does not include, host, or provide any movies, series, TV channels, or playlists.*

* **Easy setup:** Xtream Codes, M3U URLs, and local files, with multiple playlists and QR code / 6-digit PIN login from your phone or PC (no typing on a TV remote)
* **Smooth on TV and mobile:** natural navigation whether you use a TV remote or touchscreen
* **Live TV:** clean categories (hide, reorder, sort, or restore provider order), live preview, random channel surfing with back/forward history, swipe zapping, TV guide with reminders, catch-up, 4-screen view, and PiP on phones
* **Movies & Series:** fast search, poster or list view, resume watching, subtitles, parental PIN lock, built-in speed test, and local settings backup
* **Smooth playback:** handles tricky live streams that show a black screen in other players, with hardware acceleration

*No channels, movies, series, or playlists are included. You bring your own.*

* License: GPL-3.0 (`LICENSE`)
* Package ID: `dev.iptvwiser.pro`
* Independent project built from scratch in Kotlin, not affiliated with or endorsed by any third-party IPTV app or service.

---

## Features

### Accounts & playlists
* Xtream Codes login (`player_api.php`), account validation, expiry / trial / max-connections display
* M3U playlists by URL or local file (`#EXTM3U` attributes, `#EXTGRP`, `#EXTVLCOPT`, Kodi `|` params)
* Local Wi-Fi QR & PIN transfer (`LocalSetupServer` + pure-Kotlin QR encoder): send Xtream or M3U credentials from a phone or PC browser directly to Android TV (4-digit port, 6-digit numeric PIN with lockout, 10-min TTL)
* Multiple profiles with one-tap switching, account summary and sign-out
* Per-profile content cache in Room, so switching profiles is instant and offline-browsable

### Live TV
* Category sidebar with hide/reorder/sort manager (↑ / ↓ / hide / A–Z / Z–A), search, and channel numbers/logos
* Grouped "All" view sorted by category order, plus compact SQLite-indexed filter to hide channels without EPG
* Inline preview player on TV / wide screens (focus-driven) and direct TV Guide shortcut
* Now / next EPG in the channel list
* Full-screen player: channel zapping (prev/next, D-pad up/down, uniform random surfing, vertical TikTok-style swipe), PiP on phones, channel list drawer, favorites, control lock, info panel, EPG strip, catch-up entry point

### EPG
* XMLTV import from the panel (`xmltv.php`), a custom URL, or the M3U `x-tvg-url` header
* Gzip and plain XML, streaming SAX parser (handles 100k+ programmes)
* TV Guide screen: channels, day selector (yesterday → +6 days), programme details
* Programme reminders scheduled with AlarmManager → notification (boot-persistent)
* Catch-up (TV archive) playback through the Xtream `timeshift` endpoint

### Movies & series
* Left-side 3-button rail: inline search, picture-rows ↔ text-only category list toggle, and category hide/reorder/sort manager
* Poster grids per category, sort by name / rating / date added, auto-hidden zero/missing ratings
* Movie details: backdrop, poster, plot, cast, director, genre, duration, trailer (YouTube), auto-focused Play button on TV
* Series details: seasons, episodes, episode thumbnails, plot, next-episode autoplay
* "Continue watching" with resume prompt, progress bars, per-episode positions
* Related titles, favorites (long-press or heart)

### Search
* Global search across live channels, movies and series with debounce
* Category chips (All / Live / Movies / Series), persistent search history

### Player
* Two engines behind one interface with an explicit **Auto (default)** / **mpv** / **ExoPlayer** selector: **libmpv** (self-built [`openstream-mpv`](https://github.com/EMRD95/iptv-wiser-mpv) AAR, API 26+) handles MPEG-TS, HLS, AC3/EAC3/DTS and raw streams ExoPlayer cannot, while **Media3 ExoPlayer 1.11.2** (API 23+) handles `#KODIPROP` DRM (ClearKey / Widevine / PlayReady), DASH (`.mpd`), SmoothStreaming (`.ism`), and older API 23–25 devices
* Subtitles on mpv via overlay rendering on `mediacodec_embed` and automatic `vo=gpu` upgrade for bitmap codecs (PGS/DVB/DVD/teletext), with TV auto-scaling (`1.6×`), color/background styles, and live delay adjustment (`±s`)
* Default engine selectable per content type (live / movies / series); one tap switches engine
* TLS certificate verification toggle for mpv (off by default: IPTV panels often use self-signed certificates; turn it on to use the Android system CA store)
* Aspect ratio modes (auto, fit, fill, zoom, 16:9, 4:3), playback speed, buffer size
* Progressive TV remote seeking (`30s → 60s → 120s → 300s` on hold), focus halo on seek bar, fade-out controls with Back-button grace period
* Audio and subtitle track selection, subtitle language and size preferences
* External player hand-off, retry, engine switching on error
* Auto-hide controls, D-pad (`DPAD_CENTER`/`MEDIA_PLAY_PAUSE`/`CAPTIONS`/`INFO`/`MENU`) and touch navigation, immersive full screen, keep-screen-on, PiP on smartphones

### Multi-screen
* Up to 4 live channels playing simultaneously (2×2 grid) with a channel picker per tile

### Parental control
* 4-digit PIN (set / change / remove), restricted category picker (per kind)
* Restricted categories hidden (or shown locked) across live / movies / series
* PIN prompt before playing restricted content

### TMDB metadata (optional, bring your own key)
* Enriches movie and series details with a TMDB overview, genres, cast & director, normalized
  rating, year, runtime, backdrop/poster art and a YouTube trailer
* Uses the provider `tmdb_id` when present, otherwise searches TMDB and matches titles with a
  normalized, year-aware scorer (`TmdbMatcher`)
* Three credential tiers: your own TMDB v3 API key (or v4 read token), a self-hosted base URL
  (proxy / Cloudflare Worker that injects a key) or a key-server URL returning
  `{"v":1,"key":"…"}` — no key is shipped in the APK
* Responses are cached in Room for 30 days (misses for 7 days) and requests are throttled

### Languages
* 25 locales (all 408 strings translated): English (default), Français, Español,
  Español (Latinoamérica), Deutsch, Italiano, Português (Portugal), Português (Brasil),
  Русский, العربية, فارسی, Türkçe, Polski, Nederlands, Українська, Svenska, Dansk,
  Čeština, Română, Ελληνικά, 简体中文, हिन्दी, 한국어, 日本語, ภาษาไทย
* In-app language picker (Settings → Language) using AppCompat per-app locales, plus the
  Android 13+ system per-app language screen (`localeConfig`)

### Settings
* General: manual sync, skippable live sync banner, background refresh (WorkManager, configurable interval),
  top-right Speed Test, category hide/reorder/sort manager, EPG in channel lists, auto-clear cache, custom User-Agent
* Backup: local JSON export/import of settings & favorites (no passwords or secrets)
* Player: engines, buffer, aspect, subtitle size/style/language, speed
* EPG: custom URL, past/future day window, refresh now, direct reminder manager
* Parental control, playlists & profiles, Metadata (TMDB), Language, about/license
* Android 15/16 edge-to-edge safe system bar & display cutout insets

M3U profiles also get basic series detection (`S01E02` naming) and VOD detection by
extension.

---

## Screens

| Screen | Activity |
|---|---|
| Sign in / add playlist | `ui.LoginActivity` |
| Dashboard (Home, Live, Movies, Series, Search tabs) | `ui.MainActivity` |
| Movie / series details | `ui.details.DetailsActivity` |
| TV Guide | `ui.epg.EpgActivity` |
| Multi-screen | `ui.multiscreen.MultiScreenActivity` |
| Player (live / VOD / episode) | `ui.player.PlayerActivity` |
| Playlists & profiles | `ui.profiles.ProfilesActivity` |
| Settings | `ui.settings.SettingsActivity` |

## TMDB metadata

TMDB is **off by default** and needs no key from us. Open **Settings → Metadata (TMDB)** and either:

1. **Your own key** — create one free at https://www.themoviedb.org/settings/api and paste the
   v3 API key (a v4 read access token is also accepted and sent as a Bearer header), or
2. **A proxy** — set a base URL (e.g. a Cloudflare Worker like OwnTV's
   `extras/worker/tmdb`) that adds its own key; leave the API key empty, or
3. **A key server** — set a URL returning `{"v":1,"key":"…"}`; the key is fetched on demand and
   cached for 6 hours.

The details screen then shows "Metadata provided by TMDB" and fills the overview, cast, director,
genres, rating, runtime, backdrop/poster and trailer. Provider data always wins for playback;
TMDB only fills or upgrades presentation fields. All lookups are cached in the `tmdb_cache`
table and rate-limited (4 requests/second worst case).

The access-tier design (own key / self-hosted URL / key file) and the title-matching idea are
inspired by [OwnTV](https://github.com/ahXN00/OwnTV) (GPL-3.0). The implementation here is
independent (Kotlin, OkHttp, `org.json`, no shared code).

## Languages

Strings are externalised in `res/values/strings.xml`. Translations live in
`res/values-<language>/strings.xml`; missing entries fall back to English, so a locale can be
completed incrementally. To add a language: copy the base file, translate, and add the code to
`dev.openstream.tv.util.Languages.supportedTags` and `res/xml/locales_config.xml`.

## Architecture

```
app/src/main/java/dev/openstream/tv/
├── OpenStreamApp.kt          Application + AppContainer (Room DB, prefs, repository)
├── data/
│   ├── api/                  XtreamClient (player_api.php, xmltv.php, URL builders),
│   │                         M3uParser, XmltvParser (SAX), models
│   ├── db/                   Room entities, DAOs, AppDatabase (15 tables)
│   ├── prefs/                AppPrefs (typed SharedPreferences)
│   └── repo/                 ContentRepository: login, M3U import, sync engine, EPG, series info
├── notifications/            Notification channel, reminders, AlarmManager scheduler, boot receiver
├── ui/
│   ├── adapters/             RecyclerView adapters (posters, channels, programmes, episodes…)
│   ├── common/               Shared grid fragment, dialogs
│   ├── home/ live/ movies/ series/ search/ details/ epg/ multiscreen/ profiles/ settings/
│   ├── player/               PlayerEngine interface, ExoEngine, MpvEngine, MpvOptions, PlayerActivity
│   └── Nav.kt                Intent factory
├── util/                     Formatting helpers, parental-category helper
└── work/                     RefreshWorker + WorkManager scheduling
```

* **State**: Room (`Flow` queries drive the UI) + `MutableStateFlow<SyncState>` for sync progress.
* **Networking**: OkHttp + `org.json` (parsers are hand-written and unit tested).
* **Images**: Coil.
* **Sync**: one pass per profile — live categories/streams, VOD categories/streams,
  series categories/streams downloaded concurrently straight to disk — then XMLTV EPG restricted
  to the profile's channel ids and a configurable day window. Xtream JSON payloads are parsed with
  a zero-allocation UTF-8 byte scanner (`XtreamJsonScanner`) and written via 50-row batched
  compiled SQLite statements (dropping/rebuilding indices when a single profile owns the table) to
  stay fast and flat in RAM even on 300k+ item panels, while preserving user-customized category
  `hidden`/`position` flags.
* **Playback**: `PlayerEngine` abstracts libmpv and ExoPlayer (prepare/play/seek/tracks/
  speed/aspect/release). `PlayerActivity` owns the overlay UI, progress saving, channel
  zapping, episode autoplay and the parental gate. mpv options live in a pure `MpvOptions`
  builder (unit tested); an error on the MediaCodec surface profile falls back to GPU then
  software decoding. libmpv is used as the primary engine instead of libVLC: both ship
  `libc++_shared.so` builds that cannot coexist, and libmpv already covers libVLC's demuxer
  and codec range. mpv needs API 26+, older devices stay on ExoPlayer.

## Build

Requirements: JDK 17, Android SDK platform 36 + build-tools 35.0.0, Gradle 8.9 (or the
wrapper). `libmpv` is bundled as a self-built reproducible AAR (`app/libs/openstream-libmpv.aar`,
built from [`EMRD95/iptv-wiser-mpv`](https://github.com/EMRD95/iptv-wiser-mpv), package
`dev.openstream.mpv.MPVLib`, FFmpeg 9.1 + mpv + libass, 16 KB page-aligned for
`armeabi-v7a`, `arm64-v8a`, `x86_64`, no external Maven repository required).

```bash
export ANDROID_HOME=$HOME/tools/android-sdk
export JAVA_HOME=$HOME/tools/jdk-17.0.21.1+2

# Debug
./gradlew :app:assembleDebug            # -> app/build/outputs/apk/debug/
# Release (signed, R8 + resource shrinking, ABI splits)
./gradlew :app:assembleRelease          # -> app/build/outputs/apk/release/
# Unit + Robolectric tests
./gradlew :app:testDebugUnitTest
```

Release signing reads `signing/keystore.properties` (not committed, keystores are gitignored):

```properties
storeFile=signing/openstream.jks
storePassword=…
keyAlias=openstream
keyPassword=…
```

Artifacts: `app-armeabi-v7a-release.apk`, `app-arm64-v8a-release.apk`,
`app-x86_64-release.apk` and `app-universal-release.apk`.

## Tests

101 JVM tests (`app/src/test`):

* `M3uParserTest` (11) — attributes, quoted commas, `#EXTGRP`, `#EXTVLCOPT`, CRLF/BOM,
  VOD/series detection, 500-channel playlist.
* `XmltvParserTest` (8) — SAX parsing, channel/time filtering, XMLTV date formats (offsets,
  `Z`, `YYYY-MM-DD HH:MM:SS`), 2 000-programme guide.
* `FormatTest` (11) — durations, timezones, URL normalisation, stream/timeshift URL builders,
  zero-rating hiding, adult-name heuristic.
* `LocalSetupAndQrTest` (4) — 4-digit port, 6-digit PIN auth & brute-force lockout, local HTTP submission flow, and ISO/IEC 18004 QR matrix generation (V1–V6, EC-M).
* `XtreamJsonScannerTest` (3) — zero-allocation UTF-8 byte scanner: BOM, escaped keys & strings, `\uXXXX` surrogate pairs, long strings, mixed scalars, `backdrop_path` string/array, malformed input.
* `RepositorySyncTest` (10, Robolectric + MockWebServer) — real Room database and real HTTP:
  login, streaming Xtream sync, EPG, base64 short-EPG, catch-up table, VOD info, series
  episodes, favorites, continue-watching, M3U import + sync, profile deletion.
* `TmdbTest` (15) — title normalization, year extraction, candidate scoring, movie/TV payload
  parsing, JSON round-trip, image URLs, API-key / Bearer / key-less proxy requests
  (MockWebServer).
* `TmdbRepositoryTest` (8, Robolectric + MockWebServer) — search → details resolution, caching,
  negative caching, key-file credential, disabled state, connection test, cache clearing.
* `MpvOptionsTest` (18) — the mpv option set: decode profiles and fallbacks, overlay vs GPU
  subtitle modes, TV subtitle auto-scaling, progressive `SeekHelper`, IPTV-essential options,
  live vs VOD buffers, TLS verification modes, HLS vs raw-TS reconnect options, optional headers.
* `UiSmokeTest` (13, Robolectric) — Login tabs, Settings rows + settings button, Home sections,
  Live grouped channel list + categories + phone flow, huge 2,500-movie list, left rail,
  movie/series details, TMDB enrichment, TV Guide programmes, Android 15/16 system bar insets.

## Benchmarks

We tested **IPTV Wiser Pro** side by side on the same low-end **1.5 GB RAM / 2-core Android TV** setup against official release APKs, loading a huge **300,000-item playlist** (50,000 live channels, 180,000 movies, 70,000 series) and real live streams.

| In everyday use | IPTV Wiser Pro `v1.0.1` | OwnTV `v5.2.3` | IPTVnator TV `0.1.0` | Extreme InfiniTV `v1.9.0` |
|---|---|---|---|---|
| **Opening the app to a usable screen** | **~0.5 s** *(no flash)* | ~0.8 s | ~1.4 s *(white flash + spinner)* | ~1.3 s *(black screen for 1.1 s)* |
| **Loading 300,000 channels, movies & series** | **2.44 s** *(fastest)* | 7.11 s *(2.9× slower)* | 2.51 s | ≤ 4 s UI *(0.21 s HTTP)* |
| **Memory used while loading 300k items** | **52–59 MB** *(lowest)* | 610 MB *(10.3× more)* | 190 MB *(3.2× more)* | 151 MB *(2.6× more)* |
| **Scrolling through 180,000 movies** | **Smoothest** *(0.22% stutter)*\* | 2.98% stutter | 1.13% stutter | N/A *(WebView)* |
| **Memory while watching live TV (`720p`)** | **82–87 MB** *(lowest)* | 95 MB | Fails on raw `.m3u8` TS | Not captured |
| **Plays "broken" `.m3u8` links** *(raw video)* | **Yes** *(`libmpv`)* | Yes | **Error / black screen** | Not captured |

*\*Scroll smoothness measured on `v1.0.0` (UI unchanged). `Megacubo v17.8.3` (`arm64` translated) stayed on its splash screen past `15 s` at `257 MiB` RAM, and `Smarters Pro 2.1.5` (local `armeabi-v7a` bundle) could not install on `x86_64`.*

**Why it feels faster:** instant native startup with no splash screen or WebView, parallel downloads, a custom zero-allocation JSON scanner into batched SQLite writes, and built-in `libmpv` that plays streams by inspecting actual video bytes rather than trusting the file extension.

<details>
<summary>Full methodology, raw numbers &amp; v1.0.0 → v1.0.1 improvements</summary>

### 1. Real cold start: icon launch → usable Home screen (`1.5 GB` RAM, `2` cores)

Recorded with `screenrecord` from the TV launcher (1 warmup launch + `am force-stop` before each recorded launch). `TotalTime` reports Android's `am start -W`; **Launcher → UI ready** measures the video gap from leaving the launcher until the real Home UI finishes drawing (no empty shell, no loading screen):

| App | `am start -W TotalTime` | Video: leave launcher → UI ready | Visual behavior |
|---|---|---|---|
| **IPTV Wiser Pro `v1.0.1`** | `199 ms` | **`283 ms`** | Full native Home UI crossfades straight in, zero splash/flash |
| **OwnTV `v5.2.3`** | `612 ms` | `200 ms` | Native Compose TV UI appears after `612 ms` Activity start |
| **Extreme InfiniTV `v1.9.0`** | `180 ms` *(empty shell)* | `1,108 ms` | Black screen for `1.1 s` while WebView renders pairing screen |
| **IPTVnator TV shell `0.1.0`** | `437 ms` | `982 ms` | Loading splash → white flash (`+407 ms`) → spinner → UI ready |

5-run `am start -W TotalTime` median on `1.5 GB / 2 cores`: `IPTV Wiser Pro` improved from **`225 ms`** (`226 / 225 / 225 / 214 / 205 ms`) → **`216 ms`** (`227 / 223 / 202 / 208 / 216 ms`, warmup `196 ms`) after removing `WorkManagerInitializer`, deferring WorkManager/notification/reminder init off the launch window, and making `OkHttpClient` and `TmdbRepository` lazy.

### 2. Constrained low-RAM TV stress test (`1.5 GB` RAM, `2` CPU cores)

Android 16 `x86_64` TV emulator booted with `-memory 1536 -cores 2 -no-snapshot-load` (`MemTotal: 1,503,188 kB`, `MemAvailable: 551,308 kB`, `2` cores), serving `300,000` items (`59.5 MiB` JSON, blank icons) plus `ffmpeg` `720p30` H.264/AAC MPEG-TS (`ch1.ts`). Scroll smoothness measured via `dumpsys gfxinfo` across 12 rapid vertical swipes on `180,000` movies:

| App | 300k import time | Peak `TOTAL PSS` | Peak `Java Heap` | 180k Movies scroll (`gfxinfo`) | Live `720p30` playback RAM |
|---|---|---|---|---|---|
| **IPTV Wiser Pro `v1.0.1`** | **`2.44 s`** (`2.48 / 2.39 / 2.44 s`, `0.12 s` parallel dl) | **`52–54 MiB`** steady / **`59.1 MiB`** peak | **`9.8 MiB`** | **`0.22%` jank** (`1 / 451`, `v1.0.0`) | **`82.4–87.3 MiB`** (`16/4 MiB` live cap) |
| **IPTV Wiser Pro `v1.0.0`** | `3.26 s` (`3.41 / 3.26 / 3.23 s`, `2.43 s` serial dl) | `57.9 MiB` (1 s poll) | `9.4 MiB` | `0.22%` jank (`1 / 451`) | `96.0 MiB` (`48 MiB` live cap) |
| **OwnTV `v5.2.3`** | `7.11 s` | `609.6 MiB` (`10.3×`) | `176.0 MiB` (`18.0×`) | `2.98%` jank (`9 / 302`) | `95.0 MiB` |
| **IPTVnator TV shell `0.1.0`** | `2.51 s` | `189.5 MiB` (`3.2×`) | `78.1 MiB` (`8.0×`) | `1.13%` jank (`5 / 441`) | Browser error on raw TS at `.m3u8` |
| **Extreme InfiniTV `v1.9.0`** | `0.21 s` HTTP / `≤4 s` UI | `151.3 MiB` (`2.6×`) | `48.4 MiB` (`4.9×`) | N/A (WebView, `gfxinfo=0`) | Not captured |

*`v1.0.1` 300k emulator test ran with two profiles present, so `DROP/CREATE INDEX` (which activates automatically on single-profile databases) did not even contribute to the `2.44 s` result. `v1.0.1` RAM was polled every `0.25 s` (4× finer than `v1.0.0`'s `1 s` poll). Live playback `t=5 s` / `t=12 s` showed `Java + Native Heap` at `42.0 MiB` / `44.7 MiB` (`48.0 MiB` PSS idle on the Live tab after lazy ExoPlayer preview creation).*

### 3. Real public live stream startup (`iptv-org`, `START PlayerActivity` → first decoded frame)

Measured via Android `logcat` (`ActivityTaskManager: START` → `CCodecConfig: raw.crop.width`) against local `ffmpeg` MPEG-TS and live streams from `iptv-org/iptv`:

| Stream | Before (`5 MB / 5 s` default) | After `v1.0.1` (`1 MB / 2 s` probe) | Result |
|---|---|---|---|
| Local `720p30` H.264/AAC MPEG-TS | `234 ms` | **`228 ms`** (`271 / 228 / 219 ms`) | Decodes video + audio |
| ABC News AU (`720p` HLS) | — | `2,885 ms` | Decodes `1280×720` video + audio |
| ABC News IN (`720p` HLS) | `2,082 ms` | `2,179 ms` | CDN variance (+97 ms) |
| A&E Brazil (raw `720p` MPEG-TS on `.m3u8`) | `922 ms` | **`859 ms`** (−7%) | Decodes `1280×720` video + audio |
| Animal Planet BG (raw `1080p` MPEG-TS + MP2 + DVB sub on `.m3u8`) | `3,984 ms` | **`2,491 ms`** (**−37.5%**) | Decodes `1920×1080` video + audio |

*A tighter `512 KB / 1 s` probe was tested and rejected after leaving `Animal Planet BG` with a black screen; `1 MB / 2 s` keeps 100% stream compatibility while cutting slow raw-TS startup dramatically.*

### 4. Android TV idle memory & code footprint (`4 GB` RAM, `8` cores, `v1.0.0` baseline)

| App | Version | Architecture / Stack | APK size | Cold start (`4 GB`) | Total PSS (4 s) | Code PSS |
|---|---|---|---|---|---|---|
| **IPTV Wiser Pro** | `v1.0.0` | Native Kotlin + XML Views (`x86_64`) | `31.1 MiB` (`arm64`: `26.3 MiB`) | `220 ms` | `66.9 MiB` | **`5.6 MiB`** |
| **OwnTV** | `v5.2.3` | Native Kotlin + Compose TV (`x86_64`) | `43.2 MiB` (uni `59.9 MiB`) | `302 ms` | `44.3 MiB` (empty) | `6.6 MiB` |
| **Extreme InfiniTV** | `v1.9.0` | Tauri / WebView (multi-ABI) | `44.4 MiB` | `141 ms` (shell) | `111.0 MiB` | `38.4 MiB` |
| **IPTVnator TV shell** | `0.1.0` | TV shell wrapper (multi-ABI) | `26.8 MiB` | `264 ms` | `98.3 MiB` | `29.9 MiB` |
| **Megacubo** | `v17.8.3` | JS / WebView + helper (`arm64`, translated) | `75.8 MiB` | `372 ms` | `254.7 MiB` (2 PIDs) | `60.3 MiB` |

### 5. JVM 300,000-item microbenchmark (3-run median, Ryzen 7 5800X, Robolectric SDK 33)

| Metric | `v1.0.0` (`JsonReader` + Room) | `v1.0.1` (`XtreamJsonScanner` + 50-row batches) | Naive `String` + `JSONArray` (180k movies only, no DB) |
|---|---|---|---|
| Payload parsed | `71.6 MB` (300k items) | `71.6 MB` (300k items) | `42.3 MB` (180k items) |
| Wall-clock time | `2.28 s` (`131,500 items/s`) | **`1.66 s`** (`1,675 / 1,664 / 1,637 ms`, **`180,288 items/s`**) | `350 ms` (parse only, zero DB) |
| Peak JVM heap delta | `+51 MB` | **`+51 MB`** (`47–51 MB`) | `+319 MB` (6.3× higher) |
| Final SQLite DB on disk | `51.6 MB` | **`49.4 MB`** | — |

Isolated `180k` movie parse-only speed: `android.util.JsonReader` **`484 ms`** vs `XtreamJsonScanner` **`127 ms`** (**3.8× faster**). SQLite query latency: `count()` **`10.4 ms`**, category (`1,500` rows) **`41.1 ms`**, substring search (`180k` movies, `111` hits) **`63.2 ms`**.

### 6. Release APK sizes (`IPTV Wiser Pro v1.0.1`)

| APK | Size |
|---|---|
| `app-armeabi-v7a-release.apk` | `24.6 MiB` (`25.8 MB`) |
| `app-arm64-v8a-release.apk` | `26.3 MiB` (`27.6 MB`) |
| `app-x86_64-release.apk` | `31.1 MiB` (`32.6 MB`) |
| `app-universal-release.apk` | `73.1 MiB` (`76.6 MB`) |

*Caveats: Constrained `x86_64` emulator and JVM tests are not a substitute for a physical low-end ARM TV stick; `Extreme InfiniTV` showed its pairing screen during the cold-start recording (a logged-in 300k library would be equal or slower).*

</details>

## API compatibility

IPTV Wiser Pro speaks the standard Xtream Codes protocol:

| Purpose | Endpoint |
|---|---|
| Login / account | `GET {server}/player_api.php?username&password` |
| Live categories / streams | `player_api.php?action=get_live_categories` / `get_live_streams` |
| VOD categories / streams | `action=get_vod_categories` / `get_vod_streams` |
| Series categories / list | `action=get_series_categories` / `get_series` |
| Series details | `action=get_series_info&series_id=` |
| VOD details | `action=get_vod_info&vod_id=` |
| Short EPG | `action=get_short_epg&stream_id=&limit=` |
| Catch-up table | `action=get_simple_data_table&stream_id=` |
| EPG (XMLTV) | `GET {server}/xmltv.php?username&password` |
| Live stream | `{server}/live/{user}/{pass}/{id}.{m3u8\|ts}` |
| Movie | `{server}/movie/{user}/{pass}/{id}.{container}` |
| Episode | `{server}/series/{user}/{pass}/{episode_id}.{container}` |
| Catch-up | `{server}/timeshift/{user}/{pass}/{minutes}/{yyyy-MM-dd:HH-mm}/{id}.{ext}` |

## Not included

IPTV Wiser Pro stays local-first and free; some commercial features are intentionally
left out:

| Feature | Status |
|---|---|
| Cloud accounts / push messaging / analytics / crash reporting | none, local Room database only |
| Panel announcements, device management, billing, ads | none |
| In-app purchases / "premium" tiers | none, every feature is free |
| Alternative login modes (OneStream B2C, Amazon Cognito) | not implemented (Xtream Codes + M3U + LAN QR setup) |
| TMDB metadata | optional, user-supplied key / proxy / key file (no key in the APK) |
| Downloads / DVR recording, external storage import | not implemented |
| UI languages | 25 locales with in-app language picker (408/408 strings each) |

Honest notes:

* libmpv (~22 MB per ABI) makes the APKs large: a per-ABI release APK is 24–30 MB, the
  universal one ~72 MB. Use a per-ABI APK on devices.
* EPG reminders use exact alarms when the OS allows it, otherwise inexact alarms.
* The mpv engine needs API 26+; older devices fall back to ExoPlayer automatically.

## Credits

AndroidX / Material Components, Media3 (ExoPlayer), libmpv (self-built
`dev.openstream.mpv.MPVLib` / FFmpeg 9.1, GPL-3.0-or-later), OkHttp, Coil, Room, Kotlin
coroutines — all under their respective licenses.

[Movie Data (TMDB)](https://www.themoviedb.org) is used for optional metadata; this product
uses the TMDB API but is not endorsed or certified by TMDB.

Design inspiration for the optional metadata tiers, title matching and the mpv option
ladder: [OwnTV](https://github.com/ahXN00/OwnTV) by ahXN00 (GPL-3.0).

IPTV Wiser Pro is licensed under the GNU General Public License v3.0 or later.
