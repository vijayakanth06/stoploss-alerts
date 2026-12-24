"""Pure trailing stop-loss logic. No I/O here, so every rule is easy to test.

Rules, in order, each time a new accepted price arrives:
1. Track the highest price since buying (or since re-arming).
2. Pick the stop gap: the base stop %, or a tighter % from a profit tier once
   the highest price is that far above the buy price.
3. Candidate stop = highest x (1 - gap) for trailing, buy x (1 - gap) for fixed.
4. Break-even lock: once the highest price is X% above buy, the stop is at
   least the buy price.
5. The stop only moves up. Only an edit by the user can lower it.
6. Events: target reached, close to stop, stop raised, stop hit.
"""
from __future__ import annotations

from dataclasses import dataclass, field, asdict
from typing import List, Optional, Tuple
import time

RAISE_NOTE_PCT = 1.0  # tell the user when the stop has risen at least this much since the last note


@dataclass
class Rule:
    stop_pct: float
    mode: str = "trail"  # "trail" or "fixed"
    target_pct: Optional[float] = None
    breakeven_pct: Optional[float] = None
    tiers: List[Tuple[float, float]] = field(default_factory=list)  # (gain %, stop %)
    near_pct: float = 1.0
    close_only: bool = False

    def __post_init__(self):
        if not 0 < self.stop_pct < 100:
            raise ValueError("stop % must be between 0 and 100")
        if self.mode not in ("trail", "fixed"):
            raise ValueError("mode must be trail or fixed")
        self.tiers = sorted((float(g), float(s)) for g, s in self.tiers)
        for g, s in self.tiers:
            if g <= 0 or not 0 < s < 100:
                raise ValueError("each tier needs a gain above 0 and a stop % between 0 and 100")


@dataclass
class Event:
    kind: str  # stop_hit, near_stop, target, stop_raised
    title: str
    body: str


@dataclass
class Position:
    symbol: str
    buy: float
    rule: Rule
    qty: Optional[float] = None
    high: float = 0.0
    stop: float = 0.0
    state: str = "active"  # active or hit
    warned: bool = False
    target_hit: bool = False
    noted_stop: float = 0.0
    last_price: Optional[float] = None

    @classmethod
    def new(cls, symbol: str, buy: float, rule: Rule, qty: Optional[float] = None) -> "Position":
        if buy <= 0:
            raise ValueError("buy price must be above 0")
        p = cls(symbol=symbol.upper(), buy=float(buy), rule=rule, qty=qty, high=float(buy))
        p.stop = _candidate(p)
        p.noted_stop = p.stop
        p.last_price = float(buy)
        return p

    def gain_pct(self, price: Optional[float] = None) -> float:
        price = self.last_price if price is None else price
        return (price - self.buy) / self.buy * 100

    def gap_pct(self) -> Optional[float]:
        if self.last_price is None or self.state == "hit":
            return None
        return (self.last_price - self.stop) / self.last_price * 100

    def money_at_stop(self) -> Optional[float]:
        if not self.qty:
            return None
        return round((self.stop - self.buy) * self.qty, 2)

    def to_dict(self) -> dict:
        d = asdict(self)
        d["rule"]["tiers"] = [list(t) for t in self.rule.tiers]
        return d

    @classmethod
    def from_dict(cls, d: dict) -> "Position":
        d = dict(d)
        r = dict(d.pop("rule"))
        r["tiers"] = [tuple(t) for t in r.get("tiers") or []]
        return cls(rule=Rule(**r), **d)


def _gap(p: Position) -> float:
    gap = p.rule.stop_pct
    if p.rule.mode == "trail":
        peak_gain = (p.high - p.buy) / p.buy * 100
        for gain, tier_pct in p.rule.tiers:
            if peak_gain >= gain:
                gap = min(gap, tier_pct)
    return gap


def current_gap(p: Position) -> float:
    """The stop % in use right now (a profit tier may have tightened it)."""
    return _gap(p)


def _candidate(p: Position) -> float:
    base = p.high if p.rule.mode == "trail" else p.buy
    stop = base * (1 - _gap(p) / 100)
    be = p.rule.breakeven_pct
    if be is not None and (p.high - p.buy) / p.buy * 100 >= be:
        stop = max(stop, p.buy)
    return round(stop, 2)


def _inr(x: float) -> str:
    return f"₹{x:,.2f}"


def update(p: Position, price: float) -> List[Event]:
    """Feed one accepted price. Returns the events it caused."""
    if p.state == "hit":
        return []
    price = float(price)
    p.last_price = price
    events: List[Event] = []
    if price > p.high:
        p.high = price
    new_stop = _candidate(p)
    if new_stop > p.stop:
        p.stop = new_stop
        if p.stop >= p.noted_stop * (1 + RAISE_NOTE_PCT / 100):
            events.append(Event("stop_raised", f"{p.symbol} stop moved up", f"New stop {_inr(p.stop)}, highest {_inr(p.high)}"))
            p.noted_stop = p.stop
    t = p.rule.target_pct
    if t is not None and not p.target_hit and price >= p.buy * (1 + t / 100):
        p.target_hit = True
        events.append(Event("target", f"{p.symbol} reached your +{t:g}% target", f"Price {_inr(price)}, bought at {_inr(p.buy)}. Stop is {_inr(p.stop)}"))
    if price <= p.stop:
        p.state = "hit"
        events.append(Event("stop_hit", f"{p.symbol} fell below your stop", f"Price {_inr(price)} is at or under your stop {_inr(p.stop)}"))
        return events
    gap = (price - p.stop) / price * 100
    if gap < p.rule.near_pct and not p.warned:
        p.warned = True
        events.append(Event("near_stop", f"{p.symbol} is close to your stop", f"Price {_inr(price)}, {gap:.1f}% above your stop {_inr(p.stop)}"))
    elif gap >= 2 * p.rule.near_pct:
        p.warned = False
    return events


def apply_edit(p: Position, buy: float, rule: Rule, qty: Optional[float] = None) -> None:
    """The user changed the buy price or rule. The stop is worked out again from
    the highest price seen, so a wider stop % can lower it: that is the user's call."""
    if buy <= 0:
        raise ValueError("buy price must be above 0")
    p.buy, p.rule, p.qty = float(buy), rule, qty
    p.high = max(p.high, p.buy)
    p.stop = _candidate(p)
    p.noted_stop = p.stop
    p.warned = False
    p.target_hit = rule.target_pct is not None and p.high >= p.buy * (1 + rule.target_pct / 100)
    if p.state == "hit" and p.last_price is not None and p.last_price > p.stop:
        p.state = "active"


def rearm(p: Position, price: float) -> None:
    """Start watching again after a hit, from the current price."""
    p.state = "active"
    p.high = float(price)
    p.last_price = float(price)
    p.warned = False
    base_rule_stop = round(p.high * (1 - p.rule.stop_pct / 100), 2)
    p.stop = base_rule_stop if p.rule.mode == "trail" else round(price * (1 - p.rule.stop_pct / 100), 2)
    p.noted_stop = p.stop


def retune(p: Position, rule: Rule) -> None:
    """Auto mode changed the rule (for example a new daily swing). Unlike an edit
    by the user, this never lowers the stop."""
    old = p.stop
    p.rule = rule
    p.stop = max(old, _candidate(p))
