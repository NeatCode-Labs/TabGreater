# Privacy policy

*TabGreater, by NeatCode Labs — last updated 2026-12-15*

## What TabGreater collects

Nothing. The app has no server, no account, no analytics, no crash reporting and no advertising.

## What leaves your device

TabGreater fetches prices and candles **directly** from the public market-data APIs of Binance, Gate.io, Hyperliquid, Kraken, KuCoin and MEXC. Binance has separate feeds for spot and USDⓈ-M USDT perpetuals. The perpetual feed also supplies mark and index prices, funding and open interest. Requests carry your IP address and can identify the markets you follow. The app also downloads the exchanges’ public catalogues for pair search. It checks Hyperliquid more frequently because its event markets expire. What you type into the search stays on the device. The exchanges process requests under their own terms of service and privacy policies. All market-data connections use HTTPS or WSS.

As you browse older candles, the app may request exchange archives directly from Kraken (`assets.kraken.com`) or Gate (`download.gatedata.org`). On a historical perpetual chart with open interest enabled, it may request that day's public metrics from Binance (`data.binance.vision`). The requests specify a market, date, interval or the relevant parts of an archive. Drawings and indicator settings stay on the device.

The popular-pair shortcuts and daily market indices share one public USD market-cap ranking from CoinGecko (`api.coingecko.com`). Opening search, viewing indices or refreshing their widgets can request this ranking. The app sends at most one ranking request in 24 hours and retains saved data if a refresh fails. The request carries your IP address and asks for the same top 125 assets for everyone. The app calculates the indices from the ranking and stores daily readings on your device.

Charts use a WebView that loads only files bundled inside the app. Index charts are drawn on your device. Switching to weekly or monthly candles uses the same daily readings and sends no extra requests.

When you choose **Share image** or **Save to gallery**, TabGreater creates a PNG of the chart, including visible drawings. Sharing opens the Android share sheet so you can choose a recipient app. Saving writes the image to Pictures/TabGreater on Android 10 and later. On Android 8 and 9, **Save image as** opens the system file picker. Your gallery or chosen file provider may sync saved images according to your settings.

## What stays on your device

The app asks before downloading a large minute history. It keeps at most one such completed file in its private cache. You can remove this file using **Clear cache** in Android's app settings. Android may also evict it to free space.

Watchlists, chart drawings (including any text you add to them), settings, widget configuration, the exchanges' lists of markets, the candle cache and the saved ranking and index readings are stored in the app's private storage. If Android Backup is enabled on your phone, eligible app data can be included in your Android backup. "Export watchlists" writes a JSON file to a location you choose. TabGreater reads that file if you select it for import.

## Permissions

| Permission | Why |
|---|---|
| Internet, network state | fetching public market data from the exchanges and the shared CoinGecko ranking |
| Foreground service (special use), exact alarms, boot completed, wake lock | keeping home-screen widgets up to date on the cadence you choose; Android requires a foreground-service notification |
| Request ignore battery optimisations | optional; only when you tap *Battery optimisation* in Settings |

The app does not request Android's `POST_NOTIFICATIONS` permission. Widget updates use a foreground service, for which Android requires an ongoing notification. On Android 13 and later, when that permission is not granted, Android omits the foreground-service notice from the notification drawer but still lists the running service in Task Manager. Android 12 and earlier use different rules and may show the notice in the notification shade, so the app cannot promise complete invisibility. See [Android's notification-permission documentation](https://developer.android.com/develop/ui/compose/notifications/notification-permission).

## Contact

Open an issue at https://github.com/NeatCode-Labs/TabGreater/issues.
