"""Google Finance quote page. Reads attributes from the page's HTML, so a page
redesign can break it; the rotation then skips it until it works again."""
from __future__ import annotations
import re
import urllib.parse
from .base import Source, SourceError, Quote

PRICE = re.compile(r'data-last-price="([0-9.]+)"')
STAMP = re.compile(r'data-last-normal-market-timestamp="([0-9]+)"')


def parse(symbol: str, html: str) -> Quote:
    m = PRICE.search(html)
    if not m:
        raise SourceError(f"Google: price not found for {symbol}")
    s = STAMP.search(html)
    if not s:
        raise SourceError(f"Google: time not found for {symbol}")
    return Quote(symbol, float(m.group(1)), float(s.group(1)), "Google Finance")


class Google(Source):
    name = "Google Finance"

    def fetch(self, symbol: str, exchange: str = "NSE") -> Quote:
        ex = "BOM" if exchange == "BSE" else "NSE"
        url = f"https://www.google.com/finance/quote/{urllib.parse.quote(symbol)}:{ex}?hl=en"
        return parse(symbol, self.get(url))
