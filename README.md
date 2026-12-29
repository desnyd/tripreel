# TripReel

**Plan like an assistant. Relive like a director.**

A local-first Android travel companion: before the trip it is a serious itinerary planner (AI-drafted, map-verified, health-checked); after the trip it turns your photos and videos back into places, and auto-composes a clean, cinematic travel film — map camera moves, routes, vehicles and captions along a timeline.

🇨🇳 中文版见 [README.zh-CN.md](README.zh-CN.md)

- Platform: Android, native Kotlin + Jetpack Compose, `minSdk 26`
- Data: **local-first — no account, no backend, no analytics** ([ADR-0001](docs/adr/0001-local-first.md))
- Map: AMap (高德) Web Services for data + MapLibre GL for rendering ([ADR-0002](docs/adr/0002-dual-engine-map.md))
- AI: bring-your-own key — DeepSeek / OpenAI / Claude / any OpenAI-compatible endpoint ([ADR-0004](docs/adr/0004-ai-provider-abstraction.md)). **Every feature still works with zero AI configured.**
- Film: virtual-clock timeline + Travel-Story camera grammar + on-device MediaCodec export ([ADR-0003](docs/adr/0003-virtual-clock-timeline.md), [ADR-0007](docs/adr/0007-ondevice-export.md))

## What makes it different

**The film is the flagship.** After the trip you attach photos/videos to stops (automatically via EXIF GPS, or manually — manual upload is a hard guarantee, not a fallback of last resort). TripReel then renders a 9:16 (or 16:9) documentary-style film entirely on-device:

- **Virtual clock** — `cameraAt() / vehicleAt() / traveledPathAt()` are pure functions of time. What you preview is *frame-for-frame* what gets exported; there is no second renderer to drift.
- **Travel-Story camera grammar** — the vehicle glyph always occupies ~52% of the viewport's short edge, bearing locked, pitch 42°, auto overview above 150 km legs, globe projection above 800 km; day cards, media windows with Ken Burns, captions with stroke, intro/outro beats.
- **Real routes, real vehicles** — measured drive/walk/transit routes, GPX import, in-app track recording, or "trip replay" reconstructed from your stop order; vehicle mode inferred from speed (plane / high-speed rail / car / bicycle / walk / ferry).
- **Scene tuning before export** — drop scenes, reorder photos inside a stop, rewrite captions; pacing presets (compact / standard / relaxed).
- **Clean MP4, no watermark** — H.264 or H.265 (≈40% smaller), 1080p/30fps default with automatic 720p fallback, 30–90 s target length, straight into your gallery, one-tap share to WeChat.
- **Built-in soundtrack, zero copyright risk** — three BGM tracks (upbeat / warm / epic) are *synthesized by code* at runtime, plus optional on-device TTS narration that reads your captions.
- **Year in review** — merge every trip of a year into one retrospective film. *(frozen; entry in Settings)*

**The planner refuses to lie.** AI drafts are parsed as strict JSON and every stop must pass a mandatory AMap POI verification gate — self-reported distances and coordinates are never trusted (roadbook research shows self-reported mileage inflated up to 112%). Unverified stops stay visibly unverified until resolved.

**It works without AI.** Manual planning, offline text splitting for "copy-homework" import, rule-based packing lists, full film pipeline — no key, no account, nothing blocked.

## Feature overview

### Before the trip
- **AI itinerary draft** — strict-JSON output, mandatory POI verification, pace rules; or **manual planning** with the same full pipeline
- **Departure and arrival built in** — the plan starts from your origin and reaches your destination on the last day; daily earliest departure (default 08:00) and optional latest arrival
- **Mixed transport** — public transport, self-drive, or a mix (e.g. fly in, rent a car for a few days, leave by high-speed rail)
- **Ask AI to revise** — replans across all days, not just one; holiday traffic factor applied to driving time
- **Spot guides** — on-demand AI introduction and tips per stop, saved on device
- **Measured routes** — AMap driving / walking / public-transit (transit needs city names; graceful estimation fallback)
- **Itinerary health check** — long-day intensity (≤750 km & ≤8 h warn), driving rest every 2 h, altitude staircase & sleep-altitude warnings, **closed days & opening hours** parsed from AMap POI data, holiday sanity
- **Copy-homework import** — paste a guide text, share a screenshot (vision OCR), share from other apps via the system share sheet, or offline punctuation splitting; every extracted point still goes through the POI gate
- **Weather backfill** for each day · **packing list** (AI or rule template from weather/altitude/self-drive)
- **Export** — single-file HTML roadbook (offline-viewable, embedded static map, `amapuri://` deep links that open AMap navigation) + paper-style poster image
- **Expense ledger** — per-expense participants, four split modes (equal / exact amounts / weights / payer-only), AA settlement with minimal transfers and payment records, multi-currency with conversion, **receipt photo OCR** (AI), CSV export, category donut chart, budget vs actual
- **Footprint map** — cities/provinces lit up by your trips, shareable card *(frozen; entry in Settings)*

### After the trip
- **Photo attach** — EXIF GPS auto-snapping to nearest stop + manual upload fallback + auto-pick representative shots per stop (coordinate radius, photo-over-video ranking, sharpness/size)
- **Tracks** — GPX import, in-app foreground recording, or trip replay reconstruction
- **Film studio** — live virtual-clock preview, scene tuning, BGM/narration, HEVC toggle, cancel-safe export, auto-save to gallery

### In a computer browser (early)
- View, reorder and edit trips from a browser on the same Wi-Fi, after pairing with a 6-digit code; the phone is the only server and data store ([ADR-0010](docs/adr/0010-web-companion.md)). Only partly verified on real devices.

## Architecture

```
app                     shell: navigation / theme / manual DI + all v1 UI
core:model              domain model (pure JVM, serialization contract) — single source of truth
core:data               Room + repositories + KeyStore key storage + draft/copy-paste/weather services
core:domain             health-check rules, media matching, roadbook HTML, geo, packing template, BGM synth (pure JVM, unit-tested)
core:ai                 LLM provider abstraction (4 impls) + prompts/DTOs/draft conversion
core:amap               AMap Web Service client + GCJ02↔WGS84 transform, throttling, lenient JSON
core:track              GPX parsing, speed→vehicle inference, polyline smoothing/resampling (pure JVM)
core:web                Browser companion: LAN HTTP server on the phone + web page (ADR-0010)
core:media              EXIF probe (null-safe → manual fallback)
core:film               virtual clock + camera grammar (pure functions) + overlay + MediaCodec/BGM/TTS mux ← crown jewel
feature:map             MapLibre itinerary overview Composable (AMap raster style)
```

Dependency rule: `app`/`feature` → `core` only, one direction. All pure logic (timeline, rules, matching, parsing) stays on the unit-testable JVM side — 420+ tests.

## Getting started

Prerequisites: JDK 17, Android SDK (compileSdk 34); Gradle comes with the wrapper.

1. Create `local.properties` (never committed):

```properties
sdk.dir=/path/to/Android/sdk

# optional — without it the app runs fully in no-AI / no-measure mode
amap_web_key=your_amap_web_service_key
```

Optional release signing (skipped automatically when absent):

```properties
release_store_file=/path/to/keystore
release_store_password=…
release_key_alias=…
release_key_password=…
```

2. Build & test:

```bash
./gradlew :app:assembleDebug          # debug APK
./gradlew test testDebugUnitTest      # all unit tests
```

The web page bundle is committed, so building the app needs no Node. After editing `core/web/ui`, run `npm ci && npm run check && npm run build` there.

3. In-app settings: add your AMap Web-Service key and (optionally) AI provider keys — DeepSeek / OpenAI / Anthropic / any OpenAI-compatible base URL (including LAN `http://` endpoints for local models). Keys are stored in the **AndroidKeyStore** (AES-256-GCM), on-device only.

## Privacy

- The browser companion is off until you turn it on; it serves plain HTTP on your Wi-Fi only, to paired browsers, and stops after 30 idle minutes. Use it on trusted networks.
- No account, no backend, no telemetry. All trips, media references, ledgers live in your local Room database.
- API keys never leave the device except in direct requests to the provider you configured.
- Nothing sensitive in the repository: `local.properties`, keystores and logs are git-ignored; the build reads them with empty defaults, so a fresh clone builds and runs in full no-AI mode.
- Map tiles are fetched from AMap for personal use — respect AMap's terms of service when self-hosting or redistributing anything derived from them.

## Troubleshooting (device field notes)

| On-screen error | Meaning | What to do |
|---|---|---|
| 地图初始化超时 / map init timeout | offscreen map didn't get a render surface in 15 s | retry; if persistent, send the diagnostic file |
| 地图帧捕获失败 | 15 consecutive frames uncapturable | restart the app, export again |
| export failed → 720p also failed | hardware encoder refused twice | send both failure messages |
| max_tokens truncation | gateway output budget too small | fewer days, or raise the gateway limit |
| CUQPS_HAS_EXCEEDED_THE_LIMIT | AMap QPS throttle (auto-retried) | ignore if rare |

Crash-class issues: Settings → **Export diagnostics** shares a text file (crash tail + per-export success/failure log). Full table (zh) in [README.zh-CN.md](README.zh-CN.md).

## Status

v1.1 — real-device export accepted; 420+ unit tests green; R8-shrunk release ≈21 MB. Roadmap: [MILESTONES.md](MILESTONES.md).

## Documentation

| File | Contents |
|---|---|
| [GLOSSARY.md](GLOSSARY.md) | domain vocabulary — change the model here first |
| [MILESTONES.md](MILESTONES.md) | milestones & acceptance criteria |
| [docs/adr/](docs/adr/) | architecture decision records 0001–0010 |

## License

Apache License 2.0 — see [LICENSE](LICENSE).
