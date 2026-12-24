"""Auto stop: suggests stop %, target and extras from how much a stock usually moves.

It uses the average true range (ATR) of the last 14 trading days, as a % of price:
the typical daily swing. A stop closer than about 2.5 daily swings gets hit by
ordinary noise; a much wider one gives back too much. So:

    stop %       = 2.5 x ATR %, kept between 3% and 15%
    target %     = 2 x stop %   (aim to win twice what you risk)
    break-even   = once up by 1 x stop %
    tighter stop = after a gain of 2 x stop %, use 0.6 x stop %

Newly listed IPOs (under 30 trading days) swing more, so they get at least 8%.
With no history at all it falls back to 7%.
"""
from __future__ import annotations
from dataclasses import dataclass
from typing import List, Optional, Sequence

K = 2.5
MIN_STOP, MAX_STOP = 3.0, 15.0
FALLBACK = 7.0
NEW_LISTING_DAYS, NEW_LISTING_MIN = 30, 8.0


@dataclass
class Candle:
    high: float
    low: float
    close: float


@dataclass
class Suggestion:
    stop_pct: float
    target_pct: float
    breakeven_pct: float
    tiers: List[tuple]
    atr_pct: Optional[float]
    days: int
    why: str


def atr_pct(candles: Sequence[Candle], n: int = 14) -> Optional[float]:
    c = [x for x in candles if x and x.high and x.low and x.close]
    if len(c) < 2:
        return None
    trs = []
    for prev, cur in zip(c, c[1:]):
        trs.append(max(cur.high - cur.low, abs(cur.high - prev.close), abs(cur.low - prev.close)))
    trs = trs[-n:]
    return sum(trs) / len(trs) / c[-1].close * 100


def _r(x: float) -> float:
    return round(x * 2) / 2  # nearest 0.5


def suggest(candles: Sequence[Candle]) -> Suggestion:
    a = atr_pct(candles)
    days = len(candles)
    if a is None:
        stop = FALLBACK
        why = "Not enough price history yet, so a middle value is used. It updates as days pass."
    else:
        stop = min(MAX_STOP, max(MIN_STOP, _r(K * a)))
        why = f"This stock usually moves about {a:.1f}% in a day. A stop {K:g} times that, {stop:g}%, leaves room for normal ups and downs."
        if days < NEW_LISTING_DAYS and stop < NEW_LISTING_MIN:
            stop = NEW_LISTING_MIN
            why += f" It listed recently and new listings swing more, so it starts at {NEW_LISTING_MIN:g}%."
        elif stop == MAX_STOP:
            why += " That is the widest the app suggests; this stock is very jumpy."
        elif stop == MIN_STOP:
            why += " That is the closest the app suggests."
    return Suggestion(stop_pct=stop, target_pct=_r(2 * stop), breakeven_pct=_r(stop),
                      tiers=[(_r(2 * stop), max(1.5, _r(0.6 * stop)))], atr_pct=None if a is None else round(a, 2),
                      days=days, why=why)
