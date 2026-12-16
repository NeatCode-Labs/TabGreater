<h1 align="center">TabGreater</h1>

<p align="center">
  <img src="metadata/en-US/images/icon.png" width="120" alt="TabGreater app icon">
</p>

<h3 align="center">Crypto watchlist with live prices, charts and home-screen widgets. No app account, ads or tracking.</h3>

<p align="center">
  <a href="https://github.com/NeatCode-Labs/TabGreater/releases/latest"><img src="https://img.shields.io/github/v/release/NeatCode-Labs/TabGreater?style=flat-square&amp;label=version&amp;color=blue" alt="Latest release"></a>
  <a href="https://f-droid.org/packages/com.neatcode.tabgreater/"><img src="https://img.shields.io/f-droid/v/com.neatcode.tabgreater?style=flat-square&amp;label=F-Droid&amp;color=blue" alt="Version on F-Droid"></a>
  <a href="https://developer.android.com/about/versions/oreo"><img src="https://img.shields.io/badge/Android-8.0+-3DDC84?style=flat-square&amp;logo=android&amp;logoColor=white" alt="Android 8.0 or newer"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0--or--later-blue?style=flat-square" alt="GPL-3.0-or-later license"></a>
  <a href="docs/PRIVACY.md"><img src="https://img.shields.io/badge/telemetry-none-success?style=flat-square" alt="No telemetry"></a>
</p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=com.neatcode.tabgreater"><img src="https://img.shields.io/badge/Google%20Play-Download-414141?style=for-the-badge&amp;logo=googleplay" alt="Download from Google Play"></a>
  <a href="https://f-droid.org/packages/com.neatcode.tabgreater/"><img src="https://img.shields.io/badge/F--Droid-Download-1976D2?style=for-the-badge&amp;logo=f-droid" alt="Download from F-Droid"></a>
  <a href="https://github.com/NeatCode-Labs/TabGreater/releases/latest"><img src="https://img.shields.io/badge/GitHub-Download%20APK-181717?style=for-the-badge&amp;logo=github" alt="Download APK from GitHub"></a>
</p>

<p align="center">
  <a href="https://tabgreater.com">Website</a> ·
  <a href="docs/BUILDING.md">Building</a> ·
  <a href="docs/PRIVACY.md">Privacy</a> ·
  <a href="CONTRIBUTING.md">Contributing</a> ·
  <a href="SECURITY.md">Security</a>
</p>

TabGreater is a free, open-source Android watchlist for spot pairs, perpetual
contracts, event outcomes and daily crypto market indices. It shows prices from
seven exchanges on sparkline tiles. Open a chart to see
indicators where history is available. Android's foreground service keeps home-screen widgets up to date
and may show a service notice, depending on the Android version and settings.
Your phone fetches market data directly from the exchanges and CoinGecko.
TabGreater has no backend, account or tracking.

## Highlights

- **Watchlists** — swipe across the tiles or tap a list name to switch lists.
  The tiles follow your finger even when Android animations are off.
  Choose from four tile sizes: two per row (Small,
  Compact) or full width (Medium, Large). Sparkline period 1 h / 24 h / 7 d /
  30 d, five sort orders (Custom, Exchange + Pair, Pair + Exchange, Price,
  Change); drag to reorder, long-press for colour stripes, move and delete;
  JSON export and import.
- **Live prices** — WebSocket streams while the app is open on Binance,
  Gate.io, Hyperliquid, Kraken, KuCoin and BingX. MEXC prices are polled over REST.
  Most tiles can show saved candle history while new data is loading.
  After an import, empty tiles show **Loading** while the first price request
  is in progress. Each exchange can finish independently. Tap the header icon
  for details or hold it for its label. **Retry** is available for stale
  prices and errors.
- **Exchange charts** — candles / hollow / OHLC / area, timeframes 1 m … 1 M, eleven
  indicators (MA, EMA, BOLL, SAR, VOL, MACD, RSI, KDJ, CCI, DMI, OBV),
  log / auto scale and fullscreen. Swipe the interval strip or tap its arrows
  to reveal more intervals. On sources other than BingX, tap **Share** to share a PNG or save it to your
  gallery (choose a location on Android 8 and 9). Pan left or open **Chart type and
  history** to see how much has loaded. **Go to start** loads older daily,
  weekly or monthly bars in bounded batches. On intraday charts, **Earlier**
  moves back a page and **Choose date** opens a window ending on the UTC day
  you pick. Switching intraday intervals keeps that day. If there are no
  candles, you can try a longer interval without re-entering the date.
  **Latest** returns to the live feed. Coverage depends on the market,
  timeframe and exchange. Supported Kraken and Gate.io spot charts can extend
  past the live API using official exchange archives. Periods separated by a
  publication gap open separately. Large archive downloads show their size first.
- **Drawing tools** — the pencil opens 30 illustrated tools. Swipe up to see
  more tools. The scrollbar shows your position in the list. Hold a tool to
  favorite it or hold the pencil to repeat the last tool. Drag anywhere on
  the plot to position the precision cursor, then tap or press the check
  mark to place a point. Use two fingers to pan or zoom. Turn off Precision
  cursor for direct taps. Use the floating toolbar to change the color, width
  and line pattern before the first point or between points. On narrow charts,
  tap the line sample for all three settings. The preview updates as you choose.
  Placing the final point saves the drawing and its style as one undoable change
  and leaves it unselected.
  To adjust an anchor, tap the drawing and then its endpoint or **Edit points**.
  Drag anywhere to move just that point. The arrows switch between points.
  Tap the check mark or an empty spot to save, or cancel to restore the
  original. You can also drag a handle directly, move the whole drawing,
  change its style, lock it or delete it. Undo and redo in the pencil menu
  apply to the last change in this chart session. Drawings are saved per market.
- **Binance USDT perpetuals** — search for `BTCUSDT.P`, `BTC/USDT.P` or `BTC PERP`.
  The `.P` suffix identifies a perpetual contract. The header tracks the last
  trade. Tap **Futures** to select Last, Mark or Binance's Index price
  for the chart. Collapse the panel to reclaim the space. On very short screens
  or at large text sizes, the same controls open in a sheet. The selected price
  stays visible on the button and the open interest chart stays on if enabled.
  Tap Funding for full values and the next settlement, or Open interest
  for its history. The live chart loads up to 30 days of open interest observations
  as you pan. On an older intraday chart, **OI** loads the chosen UTC day's
  observations when Binance publishes a file for that date. The minimum
  sampling interval is 5 minutes. Weekly and monthly views use daily samples.
  Volume indicators apply only to traded prices.
- **Market indices** — choose Index in search to view eight indices calculated
  on your device from CoinGecko's public ranking. A tile opens the index chart.
  Use drawing tools and supported indicators on the 1D line or on 1W and 1M
  candles built from daily readings. Tap **Overview** to see the selected index’s value,
  composition, source and snapshot time. Close it to continue on the same chart.
  `BTCDOMUSDT.P` is a separate Binance contract.
- **Widgets** — one market per widget. Drops as 2 × 1 and resizes freely from
  110 × 40 dp up to 4 × 2 and beyond, always drawing the same layout. The
  sparkline is on by default. It covers 24 hours for pairs and up to 30 days
  for daily indices. The percentage shows the 24-hour change when available. Refresh
  cadence of your choice, from every 15 minutes to live, using Android's
  foreground service (the system controls how its notice appears);
  battery use depends on the refresh cadence, device and network conditions.
- **Quick add** — the five biggest coins that are not stablecoins or wrapped
  tokens are one tap away when you add a pair (ranking from CoinGecko,
  refreshed daily).
- **Market search** — browse by name, symbol, instrument type and source in "+ Add pair" and widget setup. Scroll for more results.
- **TradFi** — in **Add pair**, choose **TradFi** to browse selected indices,
  forex pairs, commodities and Treasury yields. Type and source filters still apply.
  To follow the dollar index, search for `DXY` or open **TradFi → Indices**. The result
  `DXY/USDT.P` is a BingX perpetual contract. Its price can differ from the
  underlying US Dollar Index. Trading breaks can leave gaps in the chart.
  **Paused** means the venue has suspended trading for that contract.
  During a break BingX can reject requests even for earlier candles. The
  chart shows candles already loaded for that contract and interval, marked
  **Trading paused**. If only another interval is available, tap **View**
  to open it. The chart can recover candles from the local cache after
  a restart. If no candles are available, it shows the scheduled reopening
  time when BingX provides one. The last price may be stale. When offline or
  temporarily rate-limited, you can still view saved candles marked
  **Cached history** with the opening time of the last candle.
- **Download BingX history** — enabled by default for pairs on any watchlist.
  The app prepares all nine chart intervals in the background, including those
  you have never opened. It saves up to 1,440 candles per interval and requests
  recent changes on later passes. It checks the trading schedule and queues
  paused pairs for reopening. Android may delay the work while offline or to
  save battery. Mobile data may be used. To stop automatic downloads for all
  BingX pairs, use **Settings → Watchlists → Download BingX history** or the
  switch on an empty paused chart. Charts and tiles still load when viewed.
- **BingX data** — the five contracts are available by default. Search runs
  locally. When you follow a BingX contract or open its chart, your phone
  requests prices directly from BingX without sending credentials. Use these
  contracts only for personal use with an eligible BingX account. TabGreater
  keeps live quotes in memory and caches up to 1,440 candles per contract and
  interval in the private Android cache directory. This cache is excluded
  from backups and exports. Android may reclaim it, and you can clear it in
  Android app settings. Chart image export is unavailable for BingX.
- **Sources** — Binance spot and USDⓈ-M USDT perpetuals, Gate.io, Kraken,
  KuCoin and MEXC spot markets, plus Hyperliquid spot, perpetual and outcome markets.
  BingX adds five USDT index perpetuals.
- **Display** — use Dark (default), Light, or System in Settings → Display → Theme.
  The full chart follows the selected theme. Use Watchlist refresh rate in the same section
  to set how often watchlist prices and mini-charts redraw.
- **Number formatting** uses en-US conventions, "shrink zeros" for sub-cent prices
  (`0.0₄123`).

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/watchlist.png" width="160" alt="Watchlist with sparkline tiles"><br><sub><b>Watchlist</b></sub></td>
    <td align="center"><img src="docs/screenshots/chart.png" width="160" alt="Dark BTC/USDT spot chart with four-hour candles and volume"><br><sub><b>Spot · Dark</b></sub></td>
    <td align="center"><img src="docs/screenshots/chart-light.png" width="160" alt="Light BTC/USDT perpetual chart with funding, volume, open interest and a trend line"><br><sub><b>Futures · Light</b></sub></td>
    <td align="center"><img src="docs/screenshots/widgets.png" width="160" alt="Home-screen ticker widgets"><br><sub><b>Widgets</b></sub></td>
    <td align="center"><img src="docs/screenshots/settings.png" width="160" alt="Settings showing the theme and watchlist refresh rate"><br><sub><b>Settings</b></sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/search.png" width="160" alt="BTC/USDT spot and perpetual markets selected together"><br><sub><b>Market search</b></sub></td>
    <td align="center"><img src="docs/screenshots/indices.png" width="160" alt="Eight daily indices with BTC.D and TOTAL3 selected"><br><sub><b>Indices</b></sub></td>
    <td align="center"><img src="docs/screenshots/drawing-tools.png" width="160" alt="Drawing tool icons and the precision cursor setting"><br><sub><b>Drawing tools</b></sub></td>
    <td align="center"><img src="docs/screenshots/drawing-style.png" width="160" alt="Positioning the end of a blue trend line with the floating style controls"><br><sub><b>Live preview</b></sub></td>
    <td align="center"><img src="docs/screenshots/chart-crosshair.png" width="160" alt="Crosshair at a selected time and price"><br><sub><b>Crosshair</b></sub></td>
  </tr>
</table>

## Installation

Install it from **[Google Play](https://play.google.com/store/apps/details?id=com.neatcode.tabgreater)**
or **[F-Droid](https://f-droid.org/packages/com.neatcode.tabgreater/)**, or download the
latest signed APK from **[tabgreater.com/download](https://tabgreater.com/download)** or straight from
**[GitHub Releases](https://github.com/NeatCode-Labs/TabGreater/releases/latest)**. Every GitHub release lists
the SHA-256 of the APK and of the signing certificate, so you can check what you downloaded.

F-Droid rebuilds each release from source, checks that the result matches the APK published on GitHub
and then ships that same APK, signed with the NeatCode Labs key. You can therefore move between F-Droid
and the GitHub download without uninstalling. A new release reaches F-Droid a few days after it is
tagged.

Google Play provides the `play` flavour; F-Droid and GitHub provide `foss`.
The Play build omits the auto-granted exact-alarm and direct battery-optimisation exemption
permissions; user-granted exact alarms remain available.
For updates, use the channel you installed from. The F-Droid/GitHub signing compatibility above
does not establish compatibility with Google Play. Before switching channels, export your
watchlists to JSON; an incompatible signature can require uninstalling and importing them again.

Android 8.0 (API 26) or newer. APK installs may require temporarily allowing
your browser or file manager to install unknown apps.

Widgets refresh through a foreground service. Android requires an ongoing
service notification; the app does not request `POST_NOTIFICATIONS`, and the
notification's visibility depends on Android version and system settings.
On phones with aggressive battery management (One UI, MIUI, …) set the app to
*Unrestricted* battery use — **Settings → WIDGETS → Battery optimisation** in
the app walks you through it.

## Privacy and safety

- **No app account** — TabGreater runs without a backend, analytics, crash
  reporting or ads. Individual sources have their own eligibility terms.
- **Direct connections** — prices come straight from each exchange's public
  API, so your IP address and the pairs you watch are visible to the exchanges
  you use, under their terms. All connections are HTTPS / WSS.
- **Local data** — watchlists, settings and drawings may be included in Android
  backup. The private BingX candle cache stays on the device and is excluded
  from backups and exports. You choose where to save exported files.
- **No keys, no trades** — the app never asks for exchange API keys and
  cannot place orders.

Read the complete **[Privacy policy](docs/PRIVACY.md)**.

## Disclaimer

Prices are indicative and may be delayed, incomplete or wrong. Stock tokens are
priced by trading on crypto exchanges and can differ from the share price.
TabGreater is **not financial advice** and executes no trades. Use it at your
own risk.

## Support

TabGreater is free and will stay free. If it is useful to you:

- Star the repository
- Report bugs through
  **[GitHub Issues](https://github.com/NeatCode-Labs/TabGreater/issues)**
- Share the app with people who want a watchlist that does not watch them
- Optionally **[buy us a coffee](https://ko-fi.com/neatcodelabs)** or send
  Monero (the address is in **Settings → ABOUT → Support the project**)

Donations keep the project going; they do not unlock anything in the app.

## Frequently asked questions

<details>
<summary><b>Why is Coinbase not supported?</b></summary>

Coinbase's market-data terms do not allow third-party apps to show their data
to end users, so it is left out on purpose.

</details>

<details>
<summary><b>Does TabGreater show stock prices?</b></summary>

Not from a stock exchange. TabGreater reads only the exchanges' public APIs,
with no API key. Search by a listed symbol such as `AAPLX/USD` to find tokenized shares. These tokens track shares and trade as spot pairs. Their price comes from trading on that exchange, so it can differ
from the share price and from one exchange to the next. Some exchanges trade
them around the clock, others only on weekdays; outside trading hours a tile
keeps the last price. Coverage is mostly US large caps and ETFs.

</details>

<details>
<summary><b>Is this TabTrader?</b></summary>

No. TabGreater is an independent open-source project by NeatCode Labs. It is
not affiliated with, endorsed by or connected to TabTrader or Trader
Acquisition Corp.

</details>

<details>
<summary><b>Why does the widget need a foreground service and exact alarms?</b></summary>

Android only lets an app refresh a widget on a reliable schedule from a
foreground service, and only exact alarms survive Doze at the cadence you pick.
The app does not request `POST_NOTIFICATIONS`. On Android 13 and later, when
that permission is not granted, Android hides the foreground-service notice
from the notification drawer but still lists the service in Task Manager. On
Android 12 and earlier, a service notice may appear in the notification shade.
The Google Play build drops the exact-alarm and
battery-optimisation permissions to comply with Play policy.

</details>

<details>
<summary><b>How are popular pairs and market indices calculated?</b></summary>

The app shares a single public CoinGecko ranking across search, market indices
and widgets. Shortcuts exclude stablecoins and wrapped tokens. A sent request
counts toward the 24-hour limit even if the server responds with an error.
The app keeps the previous ranking if the refresh fails.

The daily indices use the full top 125 by USD market cap, including stablecoins.
`TOTAL` sums that basket. `TOTAL2` excludes Bitcoin and `TOTAL3` excludes
Bitcoin and Ethereum. `OTHERS` excludes the ten largest assets at each reading.
`BTC.D`, `ETH.D`, `USDT.D` and `OTHERS.D` show their shares of `TOTAL`.
These definitions are specific to TabGreater and may differ from similarly
named series elsewhere. The 1D chart uses one observation per sampled UTC day.
Your device builds its history as it receives valid rankings. Offline days or
unavailable rankings can leave gaps.
An index tile on a 1-hour or 24-hour watchlist shows a labelled trend of up to
30 days. The percentage and sort order still use the chosen period. Missing
changes appear as a dash. **Chart type & history** lets you open an earlier
range separately so indicators do not carry across a missing period.

Weekly (Monday through Sunday) and calendar-month OHLC candles use the first,
highest, lowest and last **daily snapshots** of each index in UTC. Highs and lows
cover the sampled values. The chart shows the sample count for the selected
period. Each candle requires at least two observations, and each plotted
series requires at least two consecutive points or candles. While a new week or
month has only one reading, the header shows the current value and the date
indicates the end of the plotted series. Volume indicators are unavailable for
these indices, and indicators that need a price range require 1W or 1M candles.

</details>

## Building

JDK 21 and the Android SDK (platform 36) are enough — no Android Studio
required. Two product flavours exist: `foss` (GitHub Releases and F-Droid; the
default) and `play` (Google Play). See **[docs/BUILDING.md](docs/BUILDING.md)**.

```bash
./gradlew assembleFossDebug
```

## Licence

TabGreater is licensed under the **GNU General Public License v3.0 or later** —
see [LICENSE](LICENSE) and [NOTICE](NOTICE). Third-party components and their
licences are listed in [NOTICE](NOTICE) and in the app under
**Settings → ABOUT**: [KLineChart](https://github.com/klinecharts/KLineChart)
(Apache-2.0) powers the chart, the brand font is
[Righteous](https://fonts.google.com/specimen/Righteous) (SIL OFL 1.1), and
the popular pairs and market indices are powered by [CoinGecko](https://www.coingecko.com).

Exchange names are trademarks of their respective owners. TabGreater is not
affiliated with, endorsed by or sponsored by any exchange or data provider.

---

<p align="center">
  Created by <strong><a href="https://neatcodelabs.com">NeatCode Labs</a></strong><br>
  <em>Watching the markets, never the user.</em>
</p>

<p align="center">
  <a href="https://neatcodelabs.com"><img src="https://img.shields.io/badge/Website-neatcodelabs.com-blue?style=flat-square" alt="NeatCode Labs website"></a>
  <a href="https://ko-fi.com/neatcodelabs"><img src="https://img.shields.io/badge/Ko--fi-Support-ff5e5b?style=flat-square&amp;logo=ko-fi" alt="Support on Ko-fi"></a>
</p>
