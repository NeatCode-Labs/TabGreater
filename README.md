<h1 align="center">TabGreater</h1>

<p align="center">
  <img src="metadata/en-US/images/icon.png" width="120" alt="TabGreater app icon">
</p>

<h3 align="center">Crypto and TradFi watchlist with live prices, charts and home-screen widgets. No app account, ads or tracking.</h3>

<p align="center">
  <a href="https://github.com/NeatCode-Labs/TabGreater/releases/latest"><img src="https://img.shields.io/github/v/release/NeatCode-Labs/TabGreater?style=flat-square&amp;label=version&amp;color=blue" alt="Latest release"></a>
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
  <a href="https://tabgreater.com/stats#play"><picture><source media="(prefers-color-scheme: dark)" srcset="https://tabgreater.com/data/play-dark.svg"><img src="https://tabgreater.com/data/play.svg" alt="Check Google Play downloads"></picture></a>
  <a href="https://tabgreater.com/stats#fdroid"><picture><source media="(prefers-color-scheme: dark)" srcset="https://tabgreater.com/data/fdroid-dark.svg"><img src="https://tabgreater.com/data/fdroid.svg" alt="Check F-Droid APK requests"></picture></a>
  <a href="https://tabgreater.com/stats#github"><picture><source media="(prefers-color-scheme: dark)" srcset="https://tabgreater.com/data/github-dark.svg"><img src="https://tabgreater.com/data/github.svg" alt="Check GitHub APK downloads"></picture></a>
</p>

<p align="center">
  <a href="https://tabgreater.com">Website</a> ·
  <a href="docs/BUILDING.md">Building</a> ·
  <a href="docs/PRIVACY.md">Privacy</a> ·
  <a href="CONTRIBUTING.md">Contributing</a> ·
  <a href="SECURITY.md">Security</a>
</p>

TabGreater is a free, open-source Android watchlist for crypto spot pairs,
perpetual contracts, TradFi equities, ETFs, indices, forex, commodities, bonds,
event outcomes and daily crypto market indices. It streams live prices directly
from Binance, Gate.io and Hyperliquid on sparkline tiles, extends supported
macro charts with official central-bank and government archives, and keeps
home-screen widgets current using Android's foreground service. Your phone
connects directly to public market-data providers and CoinGecko. TabGreater has
no backend, account, ads or tracking.

## Highlights

- **Watchlists** — swipe across the tiles or tap a list name to switch lists.
  The tiles follow your finger even when Android animations are off.
  Choose from four tile sizes: two per row (Small, Compact) or full width
  (Medium, Large). Sparkline period 1 h / 24 h / 7 d / 30 d, five sort orders
  (Custom, Exchange + Pair, Pair + Exchange, Price, Change); drag to reorder,
  long-press for colour stripes, move and delete. Export and import lists as JSON.
  Saved pairs stay visible offline. If the app can no longer identify a saved
  market, tap its **Unavailable** tile to select it for removal.
- **Live prices** — WebSocket streams while the app is open on Binance (spot and
  USDⓈ-M perpetuals), Gate.io (spot and USDT futures) and Hyperliquid (spot,
  perpetuals, outcomes and HIP-3 TradFi). Saved candle history displays while
  new data loads. After an import, empty tiles show **Loading** while the first
  price request runs. The header warns you as soon as the watchlist loses its
  connection, even if a VPN stays active. Wi-Fi can still carry price updates
  in airplane mode. When internet access returns, the app automatically checks
  the open list, including when you return to the app. Tap the icon for **Price
  status** to see a shared connection problem, check individual exchange errors
  or **Retry** if prices still need attention. Outside regular market hours,
  TradFi tiles show a neutral **Closed**
  status instead of false staleness warnings.
- **Exchange charts** — candles / hollow / OHLC / area, timeframes 1 m … 1 M,
  eleven indicators (MA, EMA, BOLL, SAR, VOL, MACD, RSI, KDJ, CCI, DMI, OBV),
  log / auto scale and fullscreen. Swipe the interval strip or tap its arrows to
  reveal more intervals. Tap **Share** to share a PNG or save it to your gallery
  (choose a location on Android 8 and 9). Pan left or open **Chart type and
  history** to load older bars with **Go to start**, **Earlier** or **Choose
  date**. **Latest** returns to the live feed. Official public archives from
  Binance (`data.binance.vision`) and Gate.io (`download.gatedata.org`) extend
  supported spot and futures charts.
- **Drawing tools** — the pencil opens 30 illustrated tools. Hold a tool to
  favourite it or hold the pencil to repeat the last tool. Drag anywhere on the
  plot to position the precision cursor, then tap or press the check mark to
  place a point. Use two fingers to pan or zoom, or turn off Precision cursor
  for direct taps. Change colour, width and line pattern from the floating
  toolbar as you draw. Undo and redo apply to the current session, and drawings
  are saved per market.
- **Perpetuals & indicative Index prices** — follow crypto and TradFi perpetuals
  on Binance USDⓈ-M (`USDT` and `USDC`), Gate.io USDT Futures and Hyperliquid
  HIP-3. On TradFi stock and index contracts, TabGreater displays the venue's
  indicative **Index** / **Oracle** price by default to avoid perpetual funding
  distortion, with one-tap switching between **Last**, **Mark** and **Index** on
  the chart, plus funding and open interest where available.
- **TradFi markets & official macro archives** — choose **TradFi** in **+ Add
  pair** or widget setup to browse stocks, ETFs, pre-IPO markets, equity indices
  (S&P 500, Nasdaq-100, Dow Jones, Russell 2000 and regional benchmarks), forex,
  commodities and Treasury yields. Supported daily, weekly and monthly charts
  automatically extend past exchange history using official public statistical
  archives:
  - **European Central Bank (`www.ecb.europa.eu`)** — daily euro reference
    exchange rates since 1999 (cross rates calculated locally from same-day
    observations).
  - **Federal Reserve Board (`www.federalreserve.gov`)** — H.10 foreign exchange
    rates (1971–1998; BRL 1995–2007), standalone **Broad USD** nominal dollar
    index (since 2006) and H.15 Treasury constant maturity yields (from 1962).
  - **U.S. Department of the Treasury (`home.treasury.gov`)** — CC0 daily par
    yield curves (2Y, 10Y, 30Y since 1990).
  - **U.S. Energy Information Administration (`www.eia.gov`)** — weekly petroleum
    spot price averages (WTI since 1986, Brent since 1987, New York Harbor
    heating oil since 1986), displaying source and EIA release date in chart
    details.
  - **Bank for International Settlements (`data.bis.org`)** — standalone
    `WS_EER` effective exchange rate indices (since 1964/1994), shown with BIS
    attribution and non-endorsement notice.
- **Daily crypto market indices** — choose **Index** in search to view eight
  indices (`BTC.D`, `ETH.D`, `USDT.D`, `TOTAL`, `TOTAL2`, `TOTAL3`, `OTHERS`,
  `OTHERS.D`) calculated on your device from CoinGecko's public top-125 USD
  market-cap ranking. Tap **Overview** to see composition, source and snapshot
  time. `BTCDOMUSDT.P` is listed separately as a Binance perpetual contract.
- **Widgets** — one market or daily index per widget. Drops as 2 × 1 and resizes
  freely from 110 × 40 dp up to 4 × 2 and beyond. Optional sparklines cover 24
  hours for pairs and up to 30 days for daily indices. Choose timed updates
  (every 1, 2, 5 or 15 minutes) or a live connection using Android's foreground
  service. Battery use depends on cadence, device and network conditions.
  **Settings → WIDGETS → Status** reports price and chart problems separately.
  A chart timeout warning clears when that chart updates again.
- **Quick add** — the five biggest non-stablecoin, non-wrapped coins are one tap
  away when adding a pair (ranking powered by CoinGecko, cached 24 hours).
- **Display & formatting** — Dark (default), Light and System themes; adjustable
  watchlist redraw rate; en-US number formatting with "shrink zeros" for
  sub-cent prices (`0.0₄123`).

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

Install from **[Google Play](https://play.google.com/store/apps/details?id=com.neatcode.tabgreater)**
or **[F-Droid](https://f-droid.org/packages/com.neatcode.tabgreater/)**, or download the
latest signed APK from **[tabgreater.com/download](https://tabgreater.com/download)** or
**[GitHub Releases](https://github.com/NeatCode-Labs/TabGreater/releases/latest)**. Every GitHub
release lists the SHA-256 of the APK and of the signing certificate.

F-Droid rebuilds releases from source and checks that the result matches the GitHub APK.
Both channels ship the same NeatCode Labs signature, so you can switch between them without
uninstalling. The [F-Droid catalogue](https://f-droid.org/packages/com.neatcode.tabgreater/#latest)
lists the versions currently available there.

The [download statistics](https://tabgreater.com/stats) show the public Google Play milestone,
F-Droid APK requests and GitHub APK downloads separately. Updates and repeat requests can count
more than once. Follow any figure to check the source.

Google Play distributes the `play` flavour, which drops `USE_EXACT_ALARM` and
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` to comply with Play policy; user-granted exact alarms remain
available. Before switching between Google Play and the FOSS channel, export your watchlists to JSON.

Android 8.0 (API 26) or newer.

## Privacy and safety

- **No app account** — TabGreater runs without a backend, analytics, crash reporting or ads.
- **Direct connections** — your device connects directly over HTTPS / WSS to Binance, Gate.io,
  Hyperliquid, CoinGecko (≤ 1 call/24 h) and, when viewing supported macro charts, official public
  archives (ECB, Federal Reserve Board, U.S. Treasury, U.S. EIA, BIS).
- **Local data** — the app stores watchlists, settings and drawings on your device.
  Android Backup can include this data if you enable it. Transient caches are excluded.
  You choose where to save exported files.
- **No keys, no trades** — the app never asks for exchange API keys and cannot place orders.

Read the complete **[Privacy policy](docs/PRIVACY.md)**.

## Disclaimer

Prices are indicative and may be delayed, incomplete or wrong. TradFi stock perpetuals and tokenised
shares are priced on crypto venues and can differ from exchange-listed share prices. TabGreater is
**not financial advice** and executes no trades. Use it at your own risk.

## Support

TabGreater is free and will stay free. If it is useful to you:

- Star the repository
- Report bugs through **[GitHub Issues](https://github.com/NeatCode-Labs/TabGreater/issues)**
- Optionally **[buy us a coffee](https://ko-fi.com/neatcodelabs)** or send Monero (see **Settings → ABOUT → Support the project**)

Donations support development only; they never unlock features or tie into market data.

## Frequently asked questions

<details>
<summary><b>Why are some exchanges not supported?</b></summary>

TabGreater connects only to exchanges and official public data sources whose published terms permit
a free, open-source third-party client without prior written permission or a commercial
redistribution licence. Exchanges whose terms expressly prohibit third-party display apps or require
prior written consent are left out on purpose.

</details>

<details>
<summary><b>Does TabGreater show stock prices?</b></summary>

Not directly from a stock exchange. TabGreater reads public APIs from Binance, Gate.io and
Hyperliquid without API keys. TradFi stock perpetuals and tokenised shares track equities and ETFs;
where a venue publishes an indicative Index or Oracle price, TabGreater shows it by default and lets
you switch to traded Last or Mark prices on the chart. Outside regular market hours, TradFi tiles
display a neutral Closed status.

</details>

<details>
<summary><b>How can I verify a TabGreater APK?</b></summary>

NeatCode Labs publishes the file hash and signing certificate fingerprint for the FOSS build.
Follow the [verification instructions](https://tabgreater.com/download#verify) for the latest APK.
For an older release, compare against the hashes in its
[release notes](https://github.com/NeatCode-Labs/TabGreater/releases).

</details>

<details>
<summary><b>Why does the widget need a foreground service and exact alarms?</b></summary>

The foreground service keeps widgets up to date. When Android grants exact-alarm access, the
app uses it for timed updates. [Doze and other battery restrictions](https://developer.android.com/training/monitoring-device-state/doze-standby)
can delay a refresh. The app does not request `POST_NOTIFICATIONS`. On Android 13 and later,
without this permission, Android lists the service in Task Manager and hides the notice from
the notification drawer. On earlier versions, the notice may appear in the drawer.

</details>

<details>
<summary><b>How are popular pairs and daily crypto indices calculated?</b></summary>

The app shares a single public CoinGecko top-125 USD market-cap ranking across quick-add shortcuts,
daily market indices and widgets (≤ 1 request per 24 hours). Quick-add shortcuts filter out
stablecoins and wrapped tokens. The eight daily indices (`TOTAL`, `TOTAL2`, `TOTAL3`, `OTHERS`,
`BTC.D`, `ETH.D`, `USDT.D`, `OTHERS.D`) use the full top-125 basket on your device, building daily
history locally as rankings arrive.

</details>

## Building

JDK 21 and the Android SDK (platform 36) are enough — no Android Studio required. Two product
flavours exist: `foss` (GitHub Releases and F-Droid; default) and `play` (Google Play). See
**[docs/BUILDING.md](docs/BUILDING.md)**.

```bash
./gradlew assembleFossDebug
```

## Licence

TabGreater is licensed under the **GNU General Public License v3.0 or later** — see [LICENSE](LICENSE)
and [NOTICE](NOTICE). Third-party components and data sources are listed in [NOTICE](NOTICE) and in
the app under **Settings → ABOUT**: [KLineChart](https://github.com/klinecharts/KLineChart)
(Apache-2.0) powers the chart, the brand font is [Righteous](https://fonts.google.com/specimen/Righteous)
(SIL OFL 1.1), and popular pairs and daily crypto market indices are powered by
[CoinGecko](https://www.coingecko.com).

Exchange names are trademarks of their respective owners. TabGreater is not affiliated with,
endorsed by or sponsored by any exchange or data provider (including the ECB, Federal Reserve Board,
U.S. Treasury, U.S. EIA and BIS).

---

<p align="center">
  Created by <strong><a href="https://neatcodelabs.com">NeatCode Labs</a></strong><br>
  <em>Watching the markets, never the user.</em>
</p>

<p align="center">
  <a href="https://neatcodelabs.com"><img src="https://img.shields.io/badge/Website-neatcodelabs.com-blue?style=flat-square" alt="NeatCode Labs website"></a>
  <a href="https://ko-fi.com/neatcodelabs"><img src="https://img.shields.io/badge/Ko--fi-Support-ff5e5b?style=flat-square&amp;logo=ko-fi" alt="Support on Ko-fi"></a>
</p>
