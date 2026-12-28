# AGENTS.md — IPTV Wiser Pro

Guidance for coding agents working in this repository.

## Overview
- **App:** IPTV Wiser Pro (`applicationId = dev.iptvwiser.pro`, Kotlin namespace `dev.openstream.tv`), GPL-3.0-or-later native Android IPTV player (Android TV + phones/tablets).
- **Stack:** Kotlin, ViewBinding, Material Components, Room 2.7 (KSP), OkHttp 4, Coil 2, Media3 ExoPlayer 1.5, self-built `libmpv` (`app/libs/openstream-libmpv.aar`), WorkManager.
- **SDK / Java:** `compileSdk = 36`, `targetSdk = 35`, `minSdk = 21` (`mpv` requires API 26+; older devices fall back to ExoPlayer), JDK 17, Gradle 8.9.

## Project layout
```
app/src/main/java/dev/openstream/tv/
├── OpenStreamApp.kt          AppContainer (Room DB, AppPrefs, ContentRepository, TmdbRepository) + MIGRATION_1_2
├── data/
│   ├── api/                  Xtream.kt (streaming download + JsonReader), M3uParser.kt, XmltvParser.kt (SAX), Tmdb.kt
│   ├── db/                   Db.kt (Room entities, DAOs, AppDatabase, category hide/position, EPG EXISTS queries)
│   ├── prefs/                AppPrefs.kt (typed SharedPreferences; mpv default for live/movies/series)
│   ├── repo/                 ContentRepository.kt (sync, pagination, transactions), TmdbRepository.kt
│   └── transfer/             LocalSetupServer.kt (LAN HTTP on 4-digit port + 6-digit PIN with lockout for phone/PC setup)
├── notifications/            NotificationHelper.kt, Reminders.kt (AlarmManager + boot receiver)
├── ui/
│   ├── SystemBars.kt         applyEdgeToEdgeInsets() / applyCutoutInsets() (Android 15/16)
│   ├── LoginActivity.kt      Xtream / M3U URL / M3U file / Profiles + QR local setup
│   ├── MainActivity.kt       Top bar (tabs, Speed Test, Sync, Profile), sidebar, skippable sync banner
│   ├── common/               MediaGridFragment (left rail: search, view toggle, manage categories),
│   │                         CategoryManagerDialog, QrCode (pure Kotlin ISO 18004 V1-V6 EC-M),
│   │                         RemindersDialog, SettingsBackup (JSON, no credentials), SpeedTest
│   ├── live/                 LiveFragment + LiveEpgFilter (SQLite EXISTS semi-join)
│   ├── details/              DetailsActivity (auto-focus Play button, TMDB enrichment)
│   ├── epg/                  EpgActivity (in-place selection updates, stable IDs, LiveEpgFilter)
│   ├── multiscreen/          MultiScreenActivity (up to 4 live tiles)
│   ├── player/               PlayerEngine, ExoEngine, MpvEngine, MpvOptions, SeekHelper, PlayerActivity
│   ├── profiles/             ProfilesActivity
│   └── settings/             SettingsActivity
├── util/                     Format.kt, Languages.kt (25 locales, 408/408 each), PrefExt.kt
└── work/                     BackgroundRefresh.kt (WorkManager)
```

## Build & test commands
```bash
# Point to local SDK/JDK if not already set in env
export ANDROID_HOME="${ANDROID_HOME:-$HOME/tools/android-sdk}"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk-17.0.21.1+2}"

# Unit + Robolectric tests (currently 97 tests)
./gradlew :app:testDebugUnitTest

# Debug APK (app/build/outputs/apk/debug/)
./gradlew :app:assembleDebug

# Release APKs — ABI splits + universal (R8 + resource shrinking; signed if signing/keystore.properties exists)
./gradlew :app:assembleRelease
```
- No external Maven repo is required for `libmpv`: `app/libs/openstream-libmpv.aar` is self-built from [`EMRD95/iptv-wiser-mpv`](https://github.com/EMRD95/iptv-wiser-mpv) (`dev.openstream.mpv.MPVLib`: FFmpeg 9.1, mpv, libass, 16 KB page-aligned for `armeabi-v7a`, `arm64-v8a`, `x86_64`, `minSdk 26`).
- CI workflow: `.github/workflows/android.yml` runs on `main` and PRs with `platforms;android-36 build-tools;35.0.0`.

## Hard invariants & gotchas
- **Never commit signing secrets:** `signing/keystore.properties`, `signing/*.jks`, `signing/*.keystore`, `*.jks`, and `*.keystore` are gitignored. Never stage or push keystores or credentials.
- **Branding:** Keep IPTV Wiser Pro branding; do not import proprietary code, logos, or icons.
- **Room migrations:** Never re-enable `.fallbackToDestructiveMigration()`. Always add explicit `Migration(x, y)` objects in `OpenStreamApp.kt` when changing the schema.
- **Large playlists (300k+ items):** Keep Xtream sync streaming via file download + `JsonReader` chunked transactions in `Xtream.kt` / `ContentRepository.kt`. Do not load full `get_vod_streams` / `get_live_streams` / `get_series` payloads into a `String` or `JSONArray`.
- **Category ordering & visibility:** Preserve user `hidden` and `position` values across Xtream re-syncs. Route Live queries, counts, random surfing, and TV Guide through `LiveEpgFilter` so the "hide live without EPG" filter stays SQLite-indexed (`EXISTS(...)` with `epgChannelId != ''` fallback).
- **`mpv` engine (`MpvEngine.kt` / `MpvOptions.kt`):**
  - Default engine for live/movies/series is `"mpv"` on API 26+ (fallback ladder: `mediacodec_embed` → `gpu` + `mediacodec` → `gpu` software).
  - `vo=mediacodec_embed` bypasses `libass`/OSD: text subtitles are rendered through the Android overlay TextView (`sub-text` observation), and bitmap codecs (`hdmv_pgs_subtitle`, `dvd_subtitle`, `dvb_subtitle`, `xsub`, `vobsub`, `dvb_teletext`) auto-upgrade to `vo=gpu`.
  - Keep `MpvOptions.effectiveSubtitleSizeSp()` TV scaling (`1.6×` on Android TV) and native `sub-delay` control.
  - Keep `seek <seconds> absolute` semantics paired with `SeekHelper` progressive steps (`30s → 60s → 120s → 300s`).
- **Android 15/16 edge-to-edge:** Every activity must call `applyEdgeToEdgeInsets(root)` (or `applyCutoutInsets(overlay)` for fullscreen `PlayerActivity`), with `includeIme = true` on `LoginActivity`.
- **Android TV D-pad UX:**
  - Keep `exoView` / `mpvView` non-focusable in `PlayerActivity`; handle `DPAD_CENTER`/`ENTER` (show controls without triggering an instant click on `btnPlay`), `MEDIA_PLAY_PAUSE`, `CAPTIONS`, `INFO`, and `MENU` in `dispatchKeyEvent`.
  - Back closes drawers/panels first, fades controls out (`260ms`), and keeps a short grace period before exiting playback.
  - Auto-focus primary actions (`btnPlay` in `PlayerActivity`, `playBtn` in `DetailsActivity`) and avoid `notifyDataSetChanged()` when moving focus in `EpgActivity`.
- **Localization:** All 25 locales (`res/values/strings.xml` + `values-{ar,b+es+419,cs,da,de,el,es,fa,fr,hi,it,ja,ko,nl,pl,pt,pt-rBR,ro,ru,sv,th,tr,uk,zh-rCN}/strings.xml`) must stay at 100% key and format-specifier parity (`408` entries each) and match `Languages.kt` + `res/xml/locales_config.xml`.
