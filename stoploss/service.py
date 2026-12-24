"""Ties it together: watchlist records, the 20-second price check, alerts, and
the daily jobs (Auto stop refresh and IPO date alerts at 9:00, summary at 15:35)."""
from __future__ import annotations
import logging
import re
import threading
import time
from collections import deque
from datetime import datetime
from typing import Callable, Dict, List, Optional

from . import ipo as ipo_mod
from . import market
from .advisor import suggest as advise, Suggestion
from .candles import CandleCloser
from .engine import Position, Rule, update, apply_edit, rearm, retune, current_gap
from .rotation import QuoteFilter

log = logging.getLogger("stoploss")
SYMBOL = re.compile(r"^[A-Z0-9&\-]{1,20}$")


class BadInput(ValueError):
    pass


def _num(v, name, required=False, lo=None, hi=None):
    if v in (None, ""):
        if required:
            raise BadInput(f"{name} is needed")
        return None
    try:
        x = float(v)
    except (TypeError, ValueError):
        raise BadInput(f"{name} must be a number")
    if (lo is not None and x <= lo) or (hi is not None and x >= hi):
        raise BadInput(f"{name} must be between {lo:g} and {hi:g}")
    return x


def rule_from(d: dict) -> Rule:
    tiers = []
    for t in d.get("tiers") or []:
        g, s = _num(t[0], "tier gain", True, 0), _num(t[1], "tier stop %", True, 0, 100)
        tiers.append((g, s))
    try:
        return Rule(stop_pct=_num(d.get("stop_pct"), "Stop-loss %", True, 0, 100), mode=d.get("mode") or "trail",
                    target_pct=_num(d.get("target_pct"), "Profit target %", lo=0),
                    breakeven_pct=_num(d.get("breakeven_pct"), "Break-even %", lo=0),
                    tiers=tiers, close_only=bool(d.get("close_only")))
    except ValueError as e:
        if isinstance(e, BadInput):
            raise
        raise BadInput(str(e))


class Service:
    def __init__(self, cfg, store, rotator, notifier, daily_fetch: Optional[Callable] = None,
                 clock: Callable[[], float] = time.time, holidays=()):
        self.cfg, self.store, self.rotator, self.notifier = cfg, store, rotator, notifier
        self.daily_fetch = daily_fetch
        self.clock = clock
        self.holidays = set(holidays)
        self.filter = QuoteFilter(clock)
        self.closer = CandleCloser(cfg.candle_minutes)
        self.lock = threading.RLock()
        self.log = deque(maxlen=30)
        self.last_check = None
        self.trash: Dict[int, tuple] = {}  # id -> (record, time removed), for Undo

    # ---------- watchlist ----------
    def suggest(self, symbol: str, exchange: str = "NSE") -> Suggestion:
        candles = []
        if self.daily_fetch:
            try:
                candles = self.daily_fetch(symbol, exchange)
            except Exception as e:
                log.info("daily history for %s failed: %s", symbol, e)
        return advise(candles)

    def _clean(self, d: dict, editing: bool = False) -> dict:
        out = {}
        if not editing:
            sym = str(d.get("symbol", "")).strip().upper()
            if not SYMBOL.match(sym):
                raise BadInput("Use the NSE or BSE symbol, like SBIN or RELIANCE")
            out["symbol"] = sym
            ex = (d.get("exchange") or "NSE").upper()
            if ex not in ("NSE", "BSE"):
                raise BadInput("Exchange must be NSE or BSE")
            out["exchange"] = ex
        out["name"] = str(d.get("name") or "").strip()[:60]
        out["buy"] = _num(d.get("buy"), "Bought at", True, 0)
        qty = _num(d.get("qty"), "Quantity", lo=0)
        out["qty"] = qty
        out["auto"] = bool(d.get("auto"))
        out["rule"] = rule_from(d)
        if d.get("ipo_issue") not in (None, ""):
            out["ipo"] = {"issue": _num(d.get("ipo_issue"), "Issue price", True, 0), "listed_on": str(d.get("listed_on") or "")[:10]}
        return out

    def add(self, d: dict) -> dict:
        c = self._clean(d)
        p = Position.new(c["symbol"], c["buy"], c["rule"], c["qty"])
        rec = {"symbol": c["symbol"], "exchange": c["exchange"], "name": c["name"] or c["symbol"], "auto": c["auto"],
               "ipo": c.get("ipo"), "pos": p.to_dict(), "live": None, "at": None, "from": None}
        with self.lock:
            rec["id"] = self.store.save_position(rec)
        return rec

    def edit(self, pid: int, d: dict) -> dict:
        with self.lock:
            rec = self.store.position(pid)
            if not rec:
                raise KeyError(pid)
            c = self._clean(d, editing=True)
            p = Position.from_dict(rec["pos"])
            apply_edit(p, c["buy"], c["rule"], c["qty"])
            rec.update(name=c["name"] or rec["name"], auto=c["auto"], pos=p.to_dict())
            if "ipo" in c:
                rec["ipo"] = c["ipo"]
            self.store.save_position(rec)
            return rec

    def delete(self, pid: int):
        with self.lock:
            rec = self.store.position(pid)
            if not rec:
                raise KeyError(pid)
            self.store.delete_position(pid, keep_history=True)
            self.trash[pid] = (rec, self.clock())

    def restore(self, pid: int) -> dict:
        """Undo a removal: brings back the same stop, highest price and history."""
        with self.lock:
            if pid not in self.trash:
                raise KeyError(pid)
            rec, _ = self.trash.pop(pid)
            self.store.restore_position(rec)
            return rec

    def _empty_trash(self, older_than=600):
        now = self.clock()
        for pid in [k for k, (_, t) in self.trash.items() if now - t > older_than]:
            del self.trash[pid]
        self.store.purge_orphan_history(keep=list(self.trash))

    def rearm(self, pid: int) -> dict:
        with self.lock:
            rec = self.store.position(pid)
            if not rec:
                raise KeyError(pid)
            p = Position.from_dict(rec["pos"])
            rearm(p, rec.get("live") or p.last_price or p.buy)
            rec["pos"] = p.to_dict()
            self.store.save_position(rec)
            return rec

    # ---------- price checks ----------
    def tick(self, now: Optional[float] = None, force: bool = False) -> bool:
        now = now or self.clock()
        if not force and not market.is_open(datetime.fromtimestamp(now, market.IST), self.holidays):
            return False
        recs = [r for r in self.store.positions() if r["pos"]["state"] == "active"]
        items = sorted({(r["symbol"], r["exchange"]) for r in recs})
        if not items:
            return False
        quotes, lines = self.rotator.fetch(items)  # network, outside the lock
        self.last_check = now
        for l in lines:
            self._log(l, now)
        with self.lock:
            accepted: Dict[str, tuple] = {}
            for sym, q in quotes.items():
                rec0 = next((r for r in recs if r["symbol"] == sym), None)
                if rec0 and rec0["pos"].get("last_price"):
                    self.filter.seed(sym, rec0["pos"]["last_price"])
                price, why = self.filter.check(q)
                if why not in ("ok", "first price"):
                    self._log(why, now)
                if price is not None:
                    close = self.closer.add(sym, q.ts, price)
                    accepted[sym] = (price, q.ts, q.source, close)
            for r in recs:
                rec = self.store.position(r["id"])  # re-read: the user may have edited during the fetch
                if not rec or rec["pos"]["state"] != "active" or rec["symbol"] not in accepted:
                    continue
                price, ts, src, close = accepted[rec["symbol"]]
                p = Position.from_dict(rec["pos"])
                rec.update(live=price, at=ts, **{"from": src})
                use = close if p.rule.close_only else price
                if use is not None:
                    for ev in update(p, use):
                        self._event(rec["id"], ev.kind, ev.title, ev.body)
                    rec["pos"] = p.to_dict()
                self.store.add_history(rec["id"], ts, price, p.stop)
                self.store.save_position(rec)
        return True

    def _event(self, pid, kind, title, body):
        self.store.add_event(pid, kind, title, body)
        if kind != "stop_raised" or self.cfg.push_stop_raised:
            self.notifier.send(kind, title, body)

    def _log(self, text, ts=None):
        self.log.appendleft({"ts": ts or self.clock(), "text": text})
        log.info(text)

    # ---------- daily jobs ----------
    def daily(self, now: Optional[float] = None):
        now = now or self.clock()
        with self.lock:
            self._empty_trash()
        t = datetime.fromtimestamp(now, market.IST)
        today = t.date().isoformat()
        trading = market.is_trading_day(t.date(), self.holidays)
        if t.hour >= 9 and self.store.kv_get("morning") != today:
            self.store.kv_set("morning", today)
            for i in self.store.ipos():
                for title, body in ipo_mod.date_alerts(i, today):
                    self._event(None, "ipo", title, body)
            if trading:
                self.retune_auto()
        if trading and (t.hour, t.minute) >= (15, 35) and self.store.kv_get("summary") != today:
            self.store.kv_set("summary", today)
            recs = self.store.positions()
            if recs:
                self._event(None, "summary", f"Today's close: {len(recs)} stock{'s' if len(recs) != 1 else ''}", self.summary_text(recs))

    def summary_text(self, recs: List[dict]) -> str:
        lines = []
        for r in recs:
            p = Position.from_dict(r["pos"])
            price = r.get("live") or p.last_price or p.buy
            state = "stop hit" if p.state == "hit" else f"{(price - p.stop) / price * 100:.1f}% above stop"
            lines.append(f"{r['symbol']} ₹{price:,.2f} · stop ₹{p.stop:,.2f} · {p.gain_pct(price):+.1f}% · {state}")
        return "\n".join(lines)

    def retune_auto(self):
        for r in self.store.positions():
            if not r.get("auto"):
                continue
            s = self.suggest(r["symbol"], r["exchange"])
            with self.lock:
                rec = self.store.position(r["id"])
                if not rec:
                    continue
                p = Position.from_dict(rec["pos"])
                old = p.rule
                new = Rule(stop_pct=s.stop_pct, mode=old.mode,
                           target_pct=s.target_pct if old.target_pct is not None else None,
                           breakeven_pct=s.breakeven_pct if old.breakeven_pct is not None else None,
                           tiers=s.tiers if old.tiers else [], near_pct=old.near_pct, close_only=old.close_only)
                retune(p, new)
                rec["pos"], rec["why"] = p.to_dict(), s.why
                self.store.save_position(rec)
                if new.stop_pct != old.stop_pct:
                    self._log(f"Auto stop for {rec['symbol']} now {new.stop_pct:g}% (was {old.stop_pct:g}%)")

    # ---------- what the app screen shows ----------
    def snapshot(self) -> dict:
        now = self.clock()
        out = []
        for r in self.store.positions():
            p = Position.from_dict(r["pos"])
            price = r.get("live") or p.last_price
            item = {k: r.get(k) for k in ("id", "symbol", "exchange", "name", "auto", "ipo", "at", "from", "why")}
            item.update(price=price, stop=p.stop, high=p.high, buy=p.buy, qty=p.qty, state=p.state,
                        gap=None if p.state == "hit" or not price else round((price - p.stop) / price * 100, 2),
                        gain=round(p.gain_pct(price), 2) if price else None, money_at_stop=p.money_at_stop(),
                        now_pct=current_gap(p), locked=bool(p.rule.breakeven_pct is not None and p.stop >= p.buy),
                        rule={"stop_pct": p.rule.stop_pct, "mode": p.rule.mode, "target_pct": p.rule.target_pct,
                              "breakeven_pct": p.rule.breakeven_pct, "tiers": [list(t) for t in p.rule.tiers],
                              "close_only": p.rule.close_only}, target_hit=p.target_hit)
            hist = self.store.history(r["id"], 300)
            item["history"] = [[round(ts), pr, st] for ts, pr, st in hist[::max(1, len(hist) // 120)]]
            if r.get("ipo"):
                days = 0
                try:
                    days = (datetime.fromtimestamp(now, market.IST).date() - datetime.fromisoformat(r["ipo"]["listed_on"]).date()).days
                except Exception:
                    pass
                item["insight"] = ipo_mod.hold([h[1] for h in hist], r["ipo"]["issue"], p.high, days)
            out.append(item)
        t = datetime.fromtimestamp(now, market.IST)
        ipos = [dict(i, **{"insight": ipo_mod.pre_listing(i)}) for i in self.store.ipos()]
        return {"positions": out, "events": self.store.events(30), "ipos": ipos, "sources": self.rotator.status(),
                "log": list(self.log)[:8], "market_open": market.is_open(t, self.holidays), "now": now,
                "last_check": self.last_check, "phone_ready": self.notifier.configured}

    # ---------- IPOs ----------
    IPO_FIELDS = {"name": str, "status": str, "band": str, "lot": float, "open_date": str, "close_date": str,
                  "allotment_date": str, "listing_date": str, "gmp": float, "pe": float, "industry_pe": float,
                  "revenue_growth": float, "profit_growth": float, "fresh_share": float, "sme": bool}

    def save_ipo(self, d: dict, iid: Optional[int] = None) -> dict:
        rec = {}
        for k, typ in self.IPO_FIELDS.items():
            v = d.get(k)
            if v in (None, ""):
                continue
            if typ is float:
                rec[k] = _num(v, k)
            elif typ is bool:
                rec[k] = bool(v)
            else:
                rec[k] = str(v)[:80]
        if "fresh_share" in rec and rec["fresh_share"] > 1:
            rec["fresh_share"] = rec["fresh_share"] / 100  # typed as a percent
        sub = {k: _num((d.get("sub") or {}).get(k), f"subscription {k}") for k in ("all", "qib", "nii", "ret")}
        rec["sub"] = {k: v for k, v in sub.items() if v is not None}
        if not rec.get("name"):
            raise BadInput("IPO name is needed")
        for k in ("open_date", "close_date", "allotment_date", "listing_date"):
            if k in rec and not re.match(r"^\d{4}-\d{2}-\d{2}$", rec[k]):
                raise BadInput("Dates look like 2026-12-26")
        if iid:
            rec["id"] = iid
        with self.lock:
            rec["id"] = self.store.save_ipo(rec)
        return rec

    def delete_ipo(self, iid: int):
        with self.lock:
            self.store.delete_ipo(iid)

    # ---------- loop ----------
    def run_forever(self, stop: threading.Event):
        while not stop.is_set():
            try:
                self.daily()
                self.tick()
            except Exception:
                log.exception("check failed")
            stop.wait(self.cfg.tick_seconds)
