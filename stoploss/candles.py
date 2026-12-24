"""Turns ticks into candle closes, for positions set to alert only on a candle close."""
from __future__ import annotations
from typing import Dict, Optional, Tuple


class CandleCloser:
    def __init__(self, minutes: int = 5):
        self.secs = minutes * 60
        self._open: Dict[str, Tuple[int, float]] = {}  # symbol -> (bucket, last price)

    def add(self, symbol: str, ts: float, price: float) -> Optional[float]:
        """Returns the close of the previous candle when a tick starts a new one."""
        bucket = int(ts // self.secs)
        prev = self._open.get(symbol)
        self._open[symbol] = (bucket, price)
        if prev and bucket > prev[0]:
            return prev[1]
        return None

    def flush(self, symbol: str, now: float) -> Optional[float]:
        """Close the candle once its time is up even if no new tick came."""
        prev = self._open.get(symbol)
        if prev and int(now // self.secs) > prev[0]:
            del self._open[symbol]
            return prev[1]
        return None
