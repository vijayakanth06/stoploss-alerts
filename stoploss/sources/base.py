from __future__ import annotations
import json
import urllib.request
from dataclasses import dataclass
from typing import Dict, List, Optional

UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"


@dataclass
class Quote:
    symbol: str
    price: float
    ts: float  # epoch seconds of the price itself, not of the fetch
    source: str


class SourceError(Exception):
    """Raised when a source fails. RateLimited tells the rotation to back off longer."""


class RateLimited(SourceError):
    pass


class Source:
    name = "base"

    def __init__(self, timeout: float = 10.0, opener: Optional[urllib.request.OpenerDirector] = None):
        self.timeout = timeout
        self.opener = opener or urllib.request.build_opener()

    def get(self, url: str, headers: Optional[dict] = None) -> str:
        req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept-Language": "en-IN,en;q=0.9", **(headers or {})})
        try:
            with self.opener.open(req, timeout=self.timeout) as r:
                return r.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            if e.code in (403, 429):
                raise RateLimited(f"{self.name}: HTTP {e.code}") from e
            raise SourceError(f"{self.name}: HTTP {e.code}") from e
        except Exception as e:  # network, timeout, TLS
            raise SourceError(f"{self.name}: {e}") from e

    def get_json(self, url: str, headers: Optional[dict] = None):
        text = self.get(url, headers)
        try:
            return json.loads(text)
        except ValueError as e:
            raise SourceError(f"{self.name}: not JSON") from e

    def fetch(self, symbol: str, exchange: str = "NSE") -> Quote:
        raise NotImplementedError

    def fetch_many(self, items: List[tuple]) -> Dict[str, Quote]:
        """items: [(symbol, exchange)]. One failed symbol doesn't stop the rest,
        but if every symbol fails the source counts as failed."""
        out: Dict[str, Quote] = {}
        errors = []
        for sym, ex in items:
            try:
                out[sym] = self.fetch(sym, ex)
            except RateLimited:
                raise
            except SourceError as e:
                errors.append(e)
        if items and not out:
            raise errors[0] if errors else SourceError(f"{self.name}: no quotes")
        return out
