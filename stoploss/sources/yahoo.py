"""Yahoo Finance chart endpoint. Unofficial: no key, no guarantee, can change."""
from __future__ import annotations
import urllib.parse
from .base import Source, SourceError, Quote


def parse(symbol: str, data: dict) -> Quote:
    try:
        meta = data["chart"]["result"][0]["meta"]
        return Quote(symbol, float(meta["regularMarketPrice"]), float(meta["regularMarketTime"]), "Yahoo Finance")
    except (KeyError, IndexError, TypeError, ValueError) as e:
        err = (data.get("chart") or {}).get("error") if isinstance(data, dict) else None
        raise SourceError(f"Yahoo: unexpected reply for {symbol}: {err or e}")


class Yahoo(Source):
    name = "Yahoo Finance"

    def fetch(self, symbol: str, exchange: str = "NSE") -> Quote:
        ticker = symbol + (".BO" if exchange == "BSE" else ".NS")
        url = f"https://query1.finance.yahoo.com/v8/finance/chart/{urllib.parse.quote(ticker)}?interval=1m&range=1d"
        return parse(symbol, self.get_json(url))


def parse_daily(data: dict):
    from ..advisor import Candle
    try:
        q = data["chart"]["result"][0]["indicators"]["quote"][0]
    except (KeyError, IndexError, TypeError) as e:
        raise SourceError(f"Yahoo: no daily data: {e}")
    out = []
    for h, l, c in zip(q.get("high") or [], q.get("low") or [], q.get("close") or []):
        if h is not None and l is not None and c is not None:
            out.append(Candle(float(h), float(l), float(c)))
    return out


def daily_candles(src: "Yahoo", symbol: str, exchange: str = "NSE"):
    ticker = symbol + (".BO" if exchange == "BSE" else ".NS")
    url = f"https://query1.finance.yahoo.com/v8/finance/chart/{urllib.parse.quote(ticker)}?interval=1d&range=3mo"
    return parse_daily(src.get_json(url))
