# Privacy policy

*TabGreater, by NeatCode Labs — last updated 2026-12-25*

## What TabGreater collects

Nothing. The app has no server, no account, no analytics, no crash reporting and no advertising.

## What leaves your device

TabGreater fetches prices and candles **directly** from the public market-data APIs of Binance (`data-api.binance.vision`, `fapi.binance.com`, `fstream.binance.com`), Gate.io (`api.gateio.ws`, `fx-ws.gateio.ws`) and Hyperliquid (`api.hyperliquid.xyz`). Perpetual feeds also supply mark prices, indicative index/oracle prices, funding and open interest. Requests carry your IP address and can identify the markets you follow. The app also downloads these exchanges' public catalogues for local search; it checks Hyperliquid more frequently because its event markets can expire. What you type into search stays on your device. The exchanges process requests under their own terms of service and privacy policies. All market-data connections use HTTPS or WSS.

As you browse older candles or historical open interest, the app may request public archives directly from Binance (`data.binance.vision`) or Gate.io (`download.gatedata.org`). These requests specify a market, date, interval or relevant archive file. Drawings and indicator settings stay on the device.

Opening standalone official macro charts or scrolling past exchange history on supported daily, weekly or monthly TradFi charts can request public statistical datasets directly over HTTPS:

- **European Central Bank (`www.ecb.europa.eu`)** — one shared ZIP file (`eurofxref-hist.zip`) for euro reference exchange rates since 1999.
- **Federal Reserve Board (`www.federalreserve.gov`)** — standalone Nominal Broad U.S. Dollar Index (H.10, since 2006), earlier H.10 currency series (since 1971) and H.15 Treasury constant maturity yields (since 1962).
- **U.S. Department of the Treasury (`home.treasury.gov`)** — daily par yield curve tables covering 2-, 10- and 30-year maturities since 1990 (CC0).
- **U.S. Energy Information Administration (`www.eia.gov`)** — weekly petroleum spot price averages (WTI, Brent, New York Harbor heating oil).
- **Bank for International Settlements (`data.bis.org`)** — standalone `WS_EER` effective exchange rate statistics.

These institutions see your IP address and the requested dataset. TabGreater sends them no account details, watchlist, exchange identifier or drawings. Adding a pair to a watchlist does not request macro archive data.

The popular-pair shortcuts and eight daily crypto market indices share one public USD market-cap ranking from CoinGecko (`api.coingecko.com`). Opening search, viewing indices or refreshing their widgets can request this ranking. The app sends at most one ranking request in 24 hours and retains saved data if a refresh fails. The request carries your IP address and asks for the same top 125 assets for everyone. The app calculates the indices from the ranking and stores daily readings on your device.

Charts use a WebView that loads only files bundled inside the app. Daily crypto index charts are drawn on your device. Switching to weekly or monthly candles uses the same daily readings and sends no extra requests.

When you choose **Share image** or **Save to gallery**, TabGreater creates a PNG of the chart, including visible drawings. Sharing opens the Android share sheet so you can choose a recipient app. Saving writes the image to `Pictures/TabGreater` on Android 10 and later. On Android 8 and 9, **Save image as** opens the system file picker. Your gallery or chosen file provider may sync saved images according to your settings.

## What stays on your device

Watchlists, chart drawings (including any text you add to them), settings, widget configuration and saved daily index readings are stored in the app's private storage. If Android Backup is enabled on your phone, eligible user data can be included in your Android backup; transient market catalogues and candle caches are excluded. "Export watchlists" writes a JSON file to a location you choose. TabGreater reads that file if you select it for import.

Downloaded exchange history archives and official macro reference files are kept in the app's private Android cache, outside backups and exports. The app reuses cached macro files for up to 24 hours and labels any older fallback copy if a refresh fails. Android may reclaim cached files, and you can remove them with **Clear cache** in Android's app settings.

## Permissions

| Permission | Why |
|---|---|
| Internet, network state | fetching public market data from Binance, Gate.io and Hyperliquid, the shared CoinGecko ranking and official public macro archives |
| Foreground service (special use), exact alarms, boot completed, wake lock | keeping home-screen widgets up to date on the cadence you choose (system/WorkManager wake lock; no manual wake lock held by the widget service); Android requires a foreground-service notification |
| Request ignore battery optimisations | optional in the FOSS build; only when you tap *Battery optimisation* in Settings |

The app does not request Android's `POST_NOTIFICATIONS` permission. Widget updates use a foreground service, for which Android requires an ongoing notification. On Android 13 and later, when that permission is not granted, Android omits the foreground-service notice from the notification drawer but still lists the running service in Task Manager. Android 12 and earlier use different rules and may show the notice in the notification shade, so the app cannot promise complete invisibility. See [Android's notification-permission documentation](https://developer.android.com/develop/ui/compose/notifications/notification-permission).

## Contact

Open an issue at https://github.com/NeatCode-Labs/TabGreater/issues or use https://tabgreater.com/contact.
