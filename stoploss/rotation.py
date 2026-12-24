"""Asks the free price sources in turn and checks each price before it is used.

- One source per check, round robin, so each source sees only a share of calls.
- A source that fails waits before it is asked again: 30 s, then 60 s, 2 min...
  up to 30 min. Rate limits start the wait at 2 min.
- If the chosen source fails, the next healthy one is tried in the same check.
- A price older than MAX_AGE seconds, or older than the last accepted one, is dropped.
- A jump of more than JUMP_PCT from the last accepted price is held until a
  different source agrees within CONFIRM_PCT, or the same source repeats it
  in 3 checks in a row (when it is the only one answering). A held price never
  moves the stop.
"""
from __future__ import annotations
import time
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Tuple

from .sources.base import Quote, RateLimited, Source, SourceError

MAX_AGE = 15 * 60      # seconds; free sources can lag a few minutes
JUMP_PCT = 5.0
CONFIRM_PCT = 1.0


@dataclass
class Health:
    failures: int = 0
    wait_until: float = 0.0
    last_error: str = ""
    last_ok: float = 0.0
    calls: int = 0


class Rotator:
    def __init__(self, sources: List[Source], clock: Callable[[], float] = time.time):
        self.sources = sources
        self.clock = clock
        self.health: Dict[str, Health] = {s.name: Health() for s in sources}
        self.i = 0

    def _healthy(self, s: Source) -> bool:
        return self.health[s.name].wait_until <= self.clock()

    def _fail(self, s: Source, e: Exception):
        h = self.health[s.name]
        h.failures += 1
        start = 120 if isinstance(e, RateLimited) else 30
        h.wait_until = self.clock() + min(1800, start * 2 ** (h.failures - 1))
        h.last_error = str(e)

    def fetch(self, items: List[Tuple[str, str]]) -> Tuple[Dict[str, Quote], List[str]]:
        """Returns (quotes, log lines)."""
        log: List[str] = []
        n = len(self.sources)
        for k in range(n):
            s = self.sources[(self.i + k) % n]
            if not self._healthy(s):
                continue
            h = self.health[s.name]
            h.calls += 1
            try:
                quotes = s.fetch_many(items)
            except SourceError as e:
                self._fail(s, e)
                log.append(f"{s.name} failed ({e}); trying the next source")
                continue
            h.failures, h.last_ok = 0, self.clock()
            self.i = (self.i + k + 1) % n
            return quotes, log
        self.i = (self.i + 1) % n
        log.append("No source answered. Stops stay where they are.")
        return {}, log

    def status(self) -> List[dict]:
        now = self.clock()
        nxt = self.sources[self.i % len(self.sources)].name if self.sources else None
        return [{"name": s.name, "ok": self._healthy(s), "next": s.name == nxt,
                 "retry_in": max(0, int(self.health[s.name].wait_until - now)),
                 "last_error": self.health[s.name].last_error, "calls": self.health[s.name].calls} for s in self.sources]


@dataclass
class _Last:
    price: float
    ts: float
    pending: Optional[Quote] = None
    repeats: int = 0


class QuoteFilter:
    """Decides whether a quote may be used. One instance for all symbols."""

    def __init__(self, clock: Callable[[], float] = time.time):
        self.clock = clock
        self.last: Dict[str, _Last] = {}

    def seed(self, symbol: str, price: float, ts: float = 0.0):
        self.last.setdefault(symbol, _Last(price, ts))

    def check(self, q: Quote) -> Tuple[Optional[float], str]:
        """Returns (price to use or None, reason)."""
        if self.clock() - q.ts > MAX_AGE:
            return None, f"dropped {q.symbol} from {q.source}: price is {int((self.clock() - q.ts) // 60)} min old"
        last = self.last.get(q.symbol)
        if last is None:
            self.last[q.symbol] = _Last(q.price, q.ts)
            return q.price, "first price"
        if q.ts < last.ts:
            return None, f"dropped {q.symbol} from {q.source}: older than the last price"
        if last.pending:
            p = last.pending
            agrees = abs(q.price - p.price) / p.price * 100 <= CONFIRM_PCT
            if agrees and p.source == q.source and q.ts > p.ts:
                last.repeats += 1
                if last.repeats < 3:
                    last.pending = q
                    return None, f"holding {q.symbol} {q.price:.2f}: only {q.source} shows it so far"
            last.pending = None
            if agrees and (p.source != q.source or last.repeats >= 3):
                last.price, last.ts, last.repeats = q.price, q.ts, 0
                return q.price, f"{q.source} confirmed {q.symbol} at {q.price:.2f}"
            last.repeats = 0
            # second opinion disagrees: forget the held price, judge this one fresh
            msg = f"ignored {q.symbol} {p.price:.2f} from {p.source}; {q.source} showed {q.price:.2f}"
            if abs(q.price - last.price) / last.price * 100 <= JUMP_PCT:
                last.price, last.ts = q.price, q.ts
                return q.price, msg
            last.pending, last.repeats = q, 1
            return None, msg + "; holding this one too"
        move = abs(q.price - last.price) / last.price * 100
        if move > JUMP_PCT:
            last.pending, last.repeats = q, 1
            return None, f"held {q.symbol} {q.price:.2f} from {q.source} ({move:.1f}% jump) until a second source agrees"
        last.price, last.ts = q.price, q.ts
        return q.price, "ok"
