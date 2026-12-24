# Stop-loss alerts

**Android app:** open the repo's Releases page on your phone, download the latest
`StopLoss-N.apk` under "Stop-loss app" and install it (allow installs from your browser
when asked). The phone checks prices itself during market hours and pops up an alert when
a stop is hit. Open the app once, allow notifications, and tap **Allow** on the
background card. On Xiaomi, Vivo, Oppo, Realme and OnePlus phones also set the app's
battery setting to "No restrictions" and allow Autostart. Later builds install from
inside the app: tap "Check for update" at the bottom of the home screen. Source in
`android/`, built by GitHub Actions on every push. The signing key is kept only as a
locked file (`android/app/release.keystore.enc`), opened in the build with the
`SIGNING_PASSWORD` Actions secret.

The rest of this README covers the server version, which works without the phone app.

Watches your Indian stocks and listed IPOs and sends a phone alert when the price
falls to your stop-loss. The stop follows the price up and never moves down.
Alerts only: it never places or cancels orders.

Runs on your own computer or server with Python 3.9 or newer. No packages to
install, no paid services.

## What it does

- **Trailing stop:** stop = highest price since you bought × (1 − stop %). It only moves up.
  Example with 5%: buy at ₹1,000, stop ₹950. Price climbs to ₹1,200, stop ₹1,140.
  Price dips to ₹1,150, stop stays ₹1,140. Price falls to ₹1,138: alert.
- **Auto stop %:** if you don't know what to enter, Auto looks at the stock's average
  daily swing over the last 14 trading days and suggests 2.5 times that (between 3% and 15%;
  at least 8% for new listings). It refreshes every trading morning at 9:00. The stop still
  never moves down when Auto changes the %.
- **Profit target alert:** a note when your gain reaches the target (Auto: 2 × stop %).
- **Break-even lock:** once you're up by the set %, the stop never sits below your buy price.
- **Tighter stop in profit:** after a big gain the stop % shrinks (Auto: 0.6 × stop % after a gain of 2 × stop %).
- **Only at candle close:** ignores dips that recover within the candle (5 minutes by default).
  Fewer false alerts, but alerts can come up to 5 minutes later.
- **Close-to-stop warning:** a note when the price is within 1% of the stop.
- **Daily summary** at 15:35 IST with each stock's price, stop and gain.
- **IPOs:** add an IPO's numbers (price band, subscription, grey market premium, P/E,
  growth, fresh issue share, dates) and get a score out of 100 with each part explained,
  a verdict and a Low / Moderate / High risk meter. You get notes at 9:00 on its open,
  last-day, allotment and listing dates. A listed IPO you hold gets a hold score.
  These scores are the app's own rules of thumb, not advice.
- Add, edit, remove (with Undo) and re-arm stocks from a clean phone-friendly page.

## Prices: three free sources in turn

| Source | Notes |
|---|---|
| Yahoo Finance | Unofficial, no account. Can change without notice. |
| NSE website | Official prices, but needs browser cookies, often blocks servers, and its terms don't allow automated use. Used as a backup. NSE symbols only. |
| Google Finance | Reads the quote page. Breaks if Google redesigns it. |

One source is asked every 20 seconds, in turn, during 9:15 to 15:30 IST on weekdays,
so each source gets one call per minute per stock. A source that fails rests for 30 s,
then 1, 2, 4 minutes (up to 30). A price older than 15 minutes is dropped. A jump of more
than 5% is held until a second source agrees (or the same source repeats it 3 checks in a row),
so one bad price can't move your stop or send a false alert.

If you have an Upstox, Fyers or Angel One account, their free APIs give real-time prices
and would be a better main source. Ask and it can be added.

## Set up (about 10 minutes)

1. **Get the code** onto your server and go into the folder:
   ```
   cd trade-alert-app
   ```
2. **Phone alerts with ntfy** (free, no account):
   - Install **ntfy** from the Play Store.
   - Tap +, and subscribe to a topic name that is long and hard to guess, like `vk-stops-7f3k9q2m`.
     Anyone who knows the name can read the alerts.
   - In the app's settings for that topic, allow notifications to pop up and make sound.
     On Android, also turn off battery optimisation for ntfy so alerts arrive when the phone sleeps.
3. **Settings:**
   ```
   cp .env.example .env
   nano .env        # set NTFY_TOPIC to the same topic name
   ```
4. **Check prices and alerts from your server:**
   ```
   python3 -m stoploss.check RELIANCE SBIN
   python3 -m stoploss.check --suggest RELIANCE
   python3 -m stoploss.check --alert
   ```
   Each source prints OK or FAIL. One or two working sources is enough.
5. **Start the app:**
   ```
   python3 -m stoploss
   ```
   It prints the address and your token. Keep it running in `tmux` or use the
   `stoploss.service` file to run it in the background.
6. **Open it on your phone:** `http://<server-ip>:8787/` on the same Wi-Fi, enter the token once.
   In Chrome, use "Add to Home screen" to open it like an app.
   From outside your home network, use a private tunnel such as Tailscale rather than opening the port to the internet.
7. **Holidays:** put NSE's holiday dates for the year in `holidays.txt`.

## Tests

```
python3 -m pip install pytest
python3 -m pytest -q
```

## Files

- `stoploss/engine.py` trailing stop rules (pure, fully tested)
- `stoploss/advisor.py` Auto stop % from the daily swing
- `stoploss/rotation.py` source rotation, rest times and price checks
- `stoploss/sources/` Yahoo, NSE and Google readers
- `stoploss/ipo.py` IPO scores, risk meter and date alerts
- `stoploss/service.py` the 20-second check, alerts and daily jobs
- `stoploss/server.py` + `stoploss/web/index.html` the app page and its API
- `data/` your database and token (not in git)

## Limits

- Free sources can lag a few minutes and can stop working. Don't rely on this app alone for large positions.
- IPO numbers are entered by you for now; the app doesn't fetch them yet.
- Not investment advice.
