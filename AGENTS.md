# TabGreater — project rules for Codex

Free, open-source Android crypto and TradFi watchlist, GPL-3.0-or-later. Two product flavours: `foss` (default — GitHub Releases,
F-Droid) and `play` (Google Play; drops `USE_EXACT_ALARM` + `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`).
Owner: NeatCode Labs (GitHub org NeatCode-Labs). Project notes live in `docs/private/HANDOFF.md`
(local only, git-ignored) — **read it first** when it exists; public docs are `README.md`,
`docs/BUILDING.md`, `docs/PRIVACY.md`.

## Language
- Conversation with the owner: **Croatian**. Code, comments, commit messages, UI strings: **English**.
- UI labels: "Watchlists", "24 hours", "Small", "Custom", "+ Add pair", "Settings".

## Toolchain (locked — do not bump without a concrete reason; record the reason in `gradle/libs.versions.toml`)
- AGP **8.13.0** · Gradle **8.13** · Kotlin **2.4.0** · KSP **2.3.11** · JDK **21** (`JAVA_HOME` set; 17 → 21 dana 24. 8. 2026. jer F-Droidovi builderi nemaju JDK 17 — razlog zapisan u `gradle/libs.versions.toml`)
- compileSdk **36** · targetSdk **36** · minSdk **26**
- Because of compileSdk 36 / AGP 8.13: Compose BOM ≤ **2026.06.01** (Compose 1.11.x, Material3 1.4.0), core-ktx ≤ 1.18, lifecycle ≤ 2.10, OkHttp ≤ 5.4. Newer versions require compileSdk 37 + AGP 9.1 (verified from AAR metadata 2026-08-22).
- Room 2.8.4 (KSP) · DataStore 1.2.1 · WorkManager 2.11.2 · Glance 1.2.0-rc01 · webkit 1.17.0 · Koin 4.2.2 · kotlinx.serialization 1.11.0 · coroutines 1.11.0
- No Android Studio: build with `./gradlew`, install with `adb install -r`. `sdk.dir` is in `local.properties` (git-ignored).
- Emulator AVD used for verification: `Pixel_API_35_Play` (set `wm density 480` for a 360 dp frame).

## Modules
`:app` (Compose UI, Koin, navigation) · `:core:model` (pure Kotlin: Market, Ticker, Candle, Watchlist, design tokens) ·
`:core:exchange` (pure Kotlin: `ExchangeAdapter` + Binance/Gate.io/Hyperliquid, official macro archives ECB/Fed/Treasury/EIA-weekly-petroleum/BIS, `ws/ExchangeSocket` + `ws/SubscriptionBook`, `ratelimit/TokenBucket`, `ohlc/CandleAggregator`) · `:core:data` (Room, DataStore, CoinGecko top-125 ranking & daily crypto indices) ·
`:core:live` (WS manager, `LiveTickerService`, WorkManager) · `:feature:chart` (WebView + KLineChart) · `:widget` (Glance).
Package root: `com.neatcode.tabgreater`. Sources live under `src/main/kotlin`.

## Hard rules
- **No deprecated APIs.** If a call is deprecated in the locked versions, use the replacement.
- **Canonical market key** `"exchange:BASE/QUOTE"` (`MarketKey`), e.g. `binance:BTC/EUR`. Native symbols never leave the exchange adapter.
- **Never request `POST_NOTIFICATIONS`**; no notifications of any kind. The widget FGS is `specialUse`, takes no manual WakeLock, and stays out of the shade on Android 13+.
- `USE_EXACT_ALARM` is fine in `foss` (sideload/F-Droid); stripped in `play`. Lint id `ExactAlarm` is disabled in `:app`.
- Every tile/tab/chip text style uses `PlatformTextStyle(includeFontPadding = false)` (`Tight` in `ui/theme/Theme.kt`).
- Colours and geometry come from `TGColors` / `TGDimens` (`core/model/DesignTokens.kt`) — no ad-hoc hex in composables.
  Brand accent is the logo green `#85D32D`; the brand word mark uses the Righteous font (`res/font`, SIL OFL 1.1).
- Numbers: en-US formatting (`65,609.70`), decimals = exchange price precision, % always signed with 2 decimals, "shrink zeros" (`0.0₄123`) via `AnnotatedString`.
- Network: OkHttp only (REST + WebSocket), kotlinx.serialization JSON with `ignoreUnknownKeys = true`. No Ktor, no Retrofit, no Gson.
- Cost 0 €: no backend, no analytics, no crash reporting. Only strictly compliant keyless public sources: Binance, Gate.io, Hyperliquid, CoinGecko (≤ 1 call/day/device, 24 h cache, prominent clickable "Powered by CoinGecko" ≥ 10 sp attribution wherever displayed + About/README/NOTICE), and official public macro archives (ECB, Fed H.10/H.15, U.S. Treasury CC0, U.S. EIA weekly petroleum, BIS `WS_EER` with attribution/non-endorsement).
- **No exchange logos** (trademarks) — exchanges are identified by name and the two-letter monogram badge. No outbound links to exchanges, no referral codes, no "trade" buttons.
- **No other product's assets or name** anywhere in code, comments, docs or screenshots. The app is an independent design.
- Secrets never in git: `keystore.properties`, `*.jks`, `local.properties` are ignored. APKs are not committed. `docs/private/` is ignored.
- Git author is always `NeatCode Labs <NeatCode-Labs@users.noreply.github.com>`.
- **Zero-violation & simplicity policy**: Never add CSV import or BYOK (user API keys) to work around data/licensing gaps — the app must stay simple and work out of the box. Never integrate (and proactively cut if found) any source with unconfirmed or violated ToS/IP/redistribution rights (e.g. no Kraken without written consent, no KuCoin/MEXC/BingX, no Kaggle/HF/scraper reposts, no ICE DXY formula/replication, no third-party Refinitiv feeds).
- **Locale-safe casing**: Always use `Locale.ROOT` for `.lowercase()` / `.uppercase()` on symbols, streams, `MarketKey`, search queries, and archive URLs (default locale breaks Turkish `tr_TR` `I`/`i`).
- **Zero manual WakeLock**: Play's `specialUse` FGS declaration (`docs/private/google_play/fgs-special-use-declaration.txt`) explicitly states *"It takes no wake lock"*. Guarantee background reliability via pre-arming the next alarm before network I/O, `goAsync()` in broadcast receivers, `stopService` (never `startForegroundService(ACTION_STOP)`), and a WorkManager fallback in `play` flavor.
- **Safe exchange retirement**: Whenever removing an exchange from `ExchangeId`, always ship: (1) a Room migration deleting retired keys from `watchlist_items` (with `position` re-indexing), `markets`, and `chart_drawings`; (2) Glance zombie-widget reset enumerating `glanceIds` before any `live.isEmpty()` early return + purging invalid `widget_configs`; (3) startup cancellation/deletion of any legacy WorkManager jobs or cache DBs; and (4) refreshed public screenshots/KDoc/fixtures in both repos (`docs/screenshots/`, `metadata/en-US/images/phoneScreenshots/`, `TabGreater.com/public/`, `tools/chart-regression.cjs`) with zero retired exchange badges or names.
- **Price-basis consistency (TradFi Index vs Last)**: Never mix `indexPrice` with contract `Last` statistics (`open24h`, `changePct24h`, or `Last` sparkline candles) in tiles, chart headers, or widgets. Keep `PriceBasis.INDEX` sparkline candles isolated in Room via `candleCacheTimeframe(timeframe, priceBasis)` (`"${timeframe.id}:index"`). When `VERIFIED` Index history exists (Gate.io, Binance), compute 24 h change, `High`, and `Low` from the Index window anchored to `displayedPrice` (even when `forming == false`). When falling back to `Last` stats (e.g. Hyperliquid or cold start), compute both absolute and percentage 24 h changes strictly from `ticker.last` and label the mismatch (`Idx` / `Last 24h` / `24h stats from Last`). Always pass real `ticker.last` (never `displayedPrice`) to `FuturesPanel` / `FuturesDetails` under "Last".
- **Asset, manifest & CI hygiene**: Keep `abortOnError = true` in `:app`, `:core:data`, and `:core:live` lint (and run them in CI alongside `:widget:lintDebug`); keep `gradlew` executable in git (`100755`); inspect merged Android manifests with an XML parser (never raw `grep`, which matches XML comments); strip EXIF/XMP/JUMBF/C2PA metadata from all public images (`art/`, `docs/screenshots/`, `metadata/en-US/images/`, `TabGreater.com/public/`); never leave competitor names (e.g. `TradingView`) in `strings*.xml`.

## Workflow
- Follow the active global `~/.codex/AGENTS.md` for Codex delegation, including whether to use subagents, how many to use, and each one's model and reasoning effort.
- Work autonomously; ask only when the answer changes architecture.
- Verify on the emulator before calling a change done: `./gradlew assembleFossDebug`, `adb install -r`, `adb exec-out screencap -p`.
- Donations (Ko-fi, Monero) are in both flavours (`ui/settings/Donate.kt`, `Donate.ENABLED`); they must never unlock anything or be tied to data.
- F-Droid listing text lives in `metadata/en-US/` (fastlane layout, ≤ 8 `phoneScreenshots/`); add `changelogs/<versionCode>.txt` per release.
- Google Play `Main store listing` full description is plain text: strip fastlane `<b>`/`</b>` tags from `metadata/en-US/full_description.txt` when updating Play Console.
- Commits on `main`, English messages, `Co-Authored-By: Codex` footer. Push to `origin` (`https://github.com/NeatCode-Labs/TabGreater`).

## Quick commands
```bash
./gradlew assembleFossDebug
C:/Android/Sdk/platform-tools/adb.exe install -r app/build/outputs/apk/foss/debug/app-foss-debug.apk
C:/Android/Sdk/platform-tools/adb.exe shell am start -n com.neatcode.tabgreater.debug/com.neatcode.tabgreater.MainActivity
C:/Android/Sdk/platform-tools/adb.exe exec-out screencap -p > shot.png
./gradlew test :app:lintFossDebug :app:lintPlayDebug :core:data:lintDebug :core:live:lintDebug :widget:lintDebug
./gradlew assembleFossRelease   # GitHub / F-Droid APK, signed with the key named in keystore.properties
./gradlew bundlePlayRelease     # Google Play AAB
```
