# IPTV Wiser Pro

A free, open-source IPTV player for Android TV, Android phones and tablets, written from
scratch in Kotlin under the GPL-3.0. Built for the classic IPTV Smarters Pro layout — no
ads, no paywall, no cloud accounts — with Xtream Codes, M3U playlists, live TV with EPG,
movies, series, catch-up, multi-screen, parental control, self-built `libmpv` + ExoPlayer,
and background refresh.

Independent project: new code, new resources, no affiliation with or endorsement by
IPTV Smarters Pro / WHMCS Smarters.

* License: GPL-3.0 (`LICENSE`)
* Package ID: `dev.iptvwiser.pro`

## Screenshots

| Home (Android TV) | Live TV (Grouped + EPG + preview) |
|---|---|
| ![Home TV](docs/screenshots/home_tv.jpg) | ![Live TV](docs/screenshots/live_tv.jpg) |

| Movies | Login (QR & 6-digit PIN) |
|---|---|
| ![Movies TV](docs/screenshots/movies_tv.jpg) | ![Login TV](docs/screenshots/login_tv.jpg) |

*Android TV emulator screenshots using a user-supplied playlist (login screenshot shows placeholder credentials). IPTV Wiser Pro does not include, host, or provide any movies, series, TV channels, or playlists.*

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
* Two engines behind one interface: **libmpv** (self-built [`openstream-mpv`](https://github.com/EMRD95/iptv-wiser-mpv) AAR, **default** on API 26+) and **Media3 ExoPlayer** (automatic fallback on API 21–25); mpv has a direct MediaCodec surface path with a GPU and a software fallback ladder, and reads MPEG-TS, AC3/EAC3/DTS and other streams ExoPlayer cannot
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
  series categories/streams — then XMLTV EPG restricted to the profile's channel ids and a
  configurable day window. Xtream JSON payloads are streamed straight to disk and parsed with
  `android.util.JsonReader` in transactional chunks (500 rows) to keep memory flat on 300k+ item panels,
  while preserving user-customized category `hidden`/`position` flags.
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

98 JVM tests (`app/src/test`):

* `M3uParserTest` (11) — attributes, quoted commas, `#EXTGRP`, `#EXTVLCOPT`, CRLF/BOM,
  VOD/series detection, 500-channel playlist.
* `XmltvParserTest` (8) — SAX parsing, channel/time filtering, XMLTV date formats (offsets,
  `Z`, `YYYY-MM-DD HH:MM:SS`), 2 000-programme guide.
* `FormatTest` (11) — durations, timezones, URL normalisation, stream/timeshift URL builders,
  zero-rating hiding, adult-name heuristic.
* `LocalSetupAndQrTest` (4) — 4-digit port, 6-digit PIN auth & brute-force lockout, local HTTP submission flow, and ISO/IEC 18004 QR matrix generation (V1–V6, EC-M).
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

All numbers below were measured directly on this machine (nothing estimated).

### Android TV cold start & idle memory comparison

Measured in the same emulator session on Android 16 `x86_64` TV emulator (`host` Vulkan GPU, 1 warmup launch + 5 cold starts via `am start -W` after `am force-stop`, `dumpsys meminfo` 4 s after launch) using official GitHub Release APKs:

| App | Version | Architecture / Stack | APK size | Cold start median (5 runs) | Total PSS (4 s) | Code PSS |
|---|---|---|---|---|---|---|
| **IPTV Wiser Pro** | `v1.0.0` | Native Kotlin + XML Views (`x86_64`)\* | `31.1 MiB` (`arm64`: `26.3 MiB`) | **`220 ms`** (`259 / 239 / 220 / 175 / 155`) | **`66.9 MiB`** (`68,544 KB`) | **`5.6 MiB`** |
| **OwnTV** | `v5.2.3` | Native Kotlin + Compose TV (`x86_64`) | `43.2 MiB` (universal `59.9 MiB`) | `302 ms` (`286 / 302 / 319 / 289 / 307`) | **`44.3 MiB`** (`45,392 KB`) | `6.6 MiB` |
| **Extreme InfiniTV** | `v1.9.0` | Tauri / WebView (multi-ABI, native `x86_64`) | `44.4 MiB` | **`141 ms`** (`175 / 135 / 141 / 142 / 138`) | `111.0 MiB` (`113,703 KB`) | `38.4 MiB` |
| **IPTVnator TV shell** | `0.1.0` (`v0.26.0`) | TV shell wrapper (multi-ABI, native `x86_64`) | `26.8 MiB` | `264 ms` (`291 / 264 / 261 / 254 / 276`) | `98.3 MiB` (`100,617 KB`) | `29.9 MiB` |
| **Megacubo** | `v17.8.3` | JS / WebView + helper (`arm64`, translated) | `75.8 MiB` | `372 ms` (`348 / 367 / 374 / 386 / 372`) | `254.7 MiB` (`260,864 KB`, 2 PIDs) | `60.3 MiB` |
| **Smarters Pro** | `2.1.5` | Local split APK (`armeabi-v7a` only) | `47 MB` bundle (`85.5 MiB` unpacked) | N/A (`INSTALL_FAILED_NO_MATCHING_ABIS`) | N/A | N/A |

*\*Methodological notes:*
* `IPTV Wiser Pro` launched with an **existing cached test playlist** already loaded on the emulator (accounting for its `43.6 MiB` native heap vs `13.3 MiB` on freshly opened `OwnTV`), while the other 4 apps launched fresh with no playlist configured.
* `Megacubo` only ships `armeabi-v7a` / `arm64-v8a` native libraries, so it ran through Android 16's ARM translation layer on `x86_64` (its two running PIDs explain the combined `254.7 MiB` PSS).
* `Extreme InfiniTV`'s `141 ms` measures native shell Activity launch (`am start -W`); its WebView runtime brings total PSS to `111.0 MiB` (`38.4 MiB` Code PSS).
* `Smarters Pro 2.1.5` (`armeabi-v7a` split only) could not install on this `x86_64` Android 16 emulator.
### Real 300,000-item Xtream import on Android TV emulator

All apps below were pointed at the same local mock Xtream server over `adb reverse tcp:18080` (`http://127.0.0.1:18080`) serving **300,000 items** (`50,000` live / `11.3 MiB`, `180,000` movies / `42.3 MiB`, `70,000` series / `18.0 MiB` — **`71.6 MiB` total JSON**, 260 categories) on the same Android 16 `x86_64` TV emulator, sampling `dumpsys meminfo` every `1 s`:

| App | Server fetch window | UI ready observed | Peak `TOTAL PSS` | Peak `Java Heap` |
|---|---|---|---|---|
| **IPTV Wiser Pro `v1.0.0`** | **`2.76 s`** (`first REQ` → `/xmltv.php`) | **`4.87 s`** (`50000 ch · 180000 mov · 70000 ser`) | **`64.1 MiB`** (`65,624 KB`) | **`5.7 MiB`** (`5,856 KB`) |
| **IPTVnator TV shell `0.1.0`** | **`2.28 s`** (`first REQ` → last `DONE`) | **`~3.0 s`** (`180000 items` rendered at `t=3 s`) | `191.0 MiB` (`195,609 KB`, **3.0×**) | `90.3 MiB` (`92,500 KB`, **15.8×**) |
| **Extreme InfiniTV `v1.9.0`** | **`0.19 s`** (parallel HTTP transfer) | `≤14.7 s` (`get_vod_info` at `14.7 s`, 1st shot at `15 s`)\* | `170.2 MiB` (`174,284 KB`, **2.7×**) | `51.7 MiB` (`52,984 KB`, **9.1×**) |
| **OwnTV `v5.2.3`** | `5.97 s` (parallel; VOD backpressure `5.95 s`) | Confirmed synced (`50K · 180K · 70K`)\*\* | `384.4 MiB` (`393,597 KB`, **6.0×**) | `110.9 MiB` (`113,568 KB`, **19.4×**) |
| **Megacubo `v17.8.3`** | N/A | Stuck on splash past `15 s` (`arm64` translated) | `257.1 MiB` on splash | — |
| **Smarters Pro `2.1.5`** | N/A | Could not install (`armeabi-v7a` only) | N/A | N/A |

*\*`Extreme InfiniTV`'s memory spiked at `t=2 s` (`170.2 MiB`) and dropped by `t=3 s` (`122.2 MiB`), so its UI likely finished earlier than `14.7 s`; no intermediate screenshot was captured before `t=15 s`.*
*\*\*`OwnTV`'s Compose completion dialog hung `uiautomator dump`, so exact UI-ready timestamp was not captured; the server finished sending `71.6 MiB` at `5.97 s` and the screenshot confirmed all 300k items synced.*

### Constrained low-RAM TV stress test (`1.5 GB` RAM, `2` CPU cores)

Simulated a budget TV stick on the same Android 16 `x86_64` emulator booted with `-memory 1536 -cores 2 -no-snapshot-load` (`MemTotal: 1,503,188 kB`, `MemAvailable: 551,308 kB`, `2` cores), serving **300,000 items** (`59.5 MiB` JSON, blank icons) plus looping `720p30` H.264/AAC MPEG-TS live streams generated with `ffmpeg` (`ch1.ts`, `329 KB`). Scroll smoothness measured with `dumpsys gfxinfo` across 12 rapid vertical swipes on the `180,000`-movie catalog:

| App | 300k import time | Peak `TOTAL PSS` (import) | Peak `Java Heap` (import) | 180k Movies scroll (`gfxinfo`) | Swap PSS (Movies) | Live `720p30` playback (`ch1`) |
|---|---|---|---|---|---|---|
| **IPTV Wiser Pro `v1.0.0`** | **`3.12 s`** (`re-sync` to `/xmltv.php`) | **`57.9 MiB`** (`59,301 KB`) | **`9.4 MiB`** (`9,644 KB`) | **`0.22%` jank** (`1 / 451`), **`16/16/16/16 ms`** | `0.3 MiB` (during playback) | Played (`96.0 MiB` PSS, `13.0 MiB` Java, `0.52 s` open) |
| **OwnTV `v5.2.3`** | `7.11 s` (reclaimed by `t=10 s`) | `609.6 MiB` (**10.5×**) | `176.0 MiB` (**18.7×**) | `2.98%` jank (`9 / 302`), `16/16/16/19 ms` | `9.5 MiB` (`9,701 KB`) | Played (`95.0 MiB` PSS, `15.9 MiB` Java, `0.36 s` open) |
| **IPTVnator TV shell `0.1.0`** | **`2.51 s`** (`first REQ` → last `DONE`) | `189.5 MiB` (**3.3×**) | `78.1 MiB` (**8.3×**) | `1.13%` jank (`5 / 441`), `16/16/16/16 ms` | `0.4 MiB` (`364 KB`) | Browser player error on raw TS served at `.m3u8` (`122.9 MiB` PSS) |
| **Extreme InfiniTV `v1.9.0`** | **`0.21 s` HTTP** / `≤4 s` UI (`2/3` at `2 s`, done at `4 s`) | `151.3 MiB` (**2.6×**) | `48.4 MiB` (**5.1×**) | N/A (WebView compositor, `gfxinfo=0` frames) | `26.0 MiB` (`26,631 KB`) | Not triggered via tap automation |

*Note: Channel zapping latency between streams was not cleanly captured across all apps, and this is still a constrained `x86_64` emulator rather than a physical ARM TV stick.*
*Note on `IPTVnator TV shell`: the mock server returned raw MPEG-TS on `/live/bench/bench/1.m3u8` (which `libmpv` auto-detected and played cleanly), whereas `IPTVnator`'s browser player expects an HLS playlist on `.m3u8`.*

### 300,000-item Xtream sync & SQLite queries (JVM microbenchmark)

Measured across 3 consecutive runs (median reported) with a synthetic Xtream panel of **300,000 items** (`50,000` live / `11.3 MB`, `180,000` movies / `42.3 MB`, `70,000` series / `18.0 MB` — **`71.6 MB` total JSON**) served over local HTTP into a disk-backed Room/SQLite database (`ContentRepository.sync()`, `JsonReader` streaming + 500-row chunked transactions). Environment: AMD Ryzen 7 5800X, Robolectric SDK 33 on JVM.

| Metric | Streaming `JsonReader` + Room (300k items) | Naive `String` + `JSONArray` (180k movies only, no DB) |
|---|---|---|
| Total payload parsed | `71.6 MB` (300,000 items) | `42.3 MB` (180,000 items) |
| Wall-clock time | **`2.28 s`** (`2,281 / 2,274 / 2,347 ms`, ~`131,500 items/s`) | `350 ms` (parse only, zero DB writes) |
| Peak JVM heap delta | **`+51 MB`** (`+49 / +52 / +51 MB`) | **`+319 MB`** (`+331 / +319 / +317 MB` — **6.3× higher**) |
| Final SQLite DB on disk | `51.6 MB` | — |

SQLite query latency on that 300,000-item disk-backed DB (median of 3 runs):
* `count()` across 50k live + 180k movies: **`10.4 ms`** (`10.38 / 10.26 / 10.53 ms`)
* Category query (`1,500` movie rows): **`41.1 ms`** (`41.11 / 43.02 / 40.26 ms`)
* Substring search across `180,000` movies (`111` hits): **`61.8 ms`** (`61.99 / 61.80 / 59.93 ms`)

### Release APK sizes (`IPTV Wiser Pro`)

| APK | Size |
|---|---|
| `app-armeabi-v7a-release.apk` | `24.6 MiB` (`25.8 MB`) |
| `app-arm64-v8a-release.apk` | `26.3 MiB` (`27.6 MB`) |
| `app-x86_64-release.apk` | `31.1 MiB` (`32.6 MB`) |
| `app-universal-release.apk` | `73.1 MiB` (`76.6 MB`) |

*Caveats: Desktop JVM/Robolectric and x86_64 emulator numbers show baseline startup, memory footprint, and parser efficiency, not low-end ARM TV stick latency or provider/network speed.*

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
