"""NSE's own website JSON. Official prices, but the site needs browser cookies,
often blocks servers and data-centre addresses, and its terms don't allow
automated use. So it is the last fallback, and it covers NSE symbols only."""
from __future__ import annotations
import http.cookiejar
import time
import urllib.parse
import urllib.request
from datetime import datetime
from .base import Source, SourceError, Quote
from ..market import IST


def parse(symbol: str, data: dict) -> Quote:
    try:
        price = float(data["priceInfo"]["lastPrice"])
        stamp = data["metadata"]["lastUpdateTime"]  # e.g. "24-Dec-2026 10:15:30"
        ts = datetime.strptime(stamp, "%d-%b-%Y %H:%M:%S").replace(tzinfo=IST).timestamp()
        return Quote(symbol, price, ts, "NSE website")
    except (KeyError, TypeError, ValueError) as e:
        raise SourceError(f"NSE: unexpected reply for {symbol}: {e}")


class NSE(Source):
    name = "NSE website"
    BASE = "https://www.nseindia.com"

    def __init__(self, *a, **kw):
        if "opener" not in kw:
            self.jar = http.cookiejar.CookieJar()
            kw["opener"] = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.jar))
        super().__init__(*a, **kw)
        self._warm = 0.0

    def _warmup(self):
        if time.time() - self._warm > 600:  # cookies go stale; refresh every 10 min
            self.get(self.BASE + "/", {"Accept": "text/html"})
            self._warm = time.time()

    def fetch(self, symbol: str, exchange: str = "NSE") -> Quote:
        if exchange != "NSE":
            raise SourceError("NSE: BSE symbols not covered")
        self._warmup()
        url = f"{self.BASE}/api/quote-equity?symbol={urllib.parse.quote(symbol)}"
        return parse(symbol, self.get_json(url, {"Accept": "application/json", "Referer": self.BASE + "/"}))
