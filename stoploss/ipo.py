"""IPO scores. These are the app's own rules of thumb from public numbers, shown
with every part so you can see why. They are not advice.

Before listing (score out of 100, from the parts that have data):
  Demand       30  subscription by big funds (QIB), else overall
  Grey market  20  grey market premium % (unofficial)
  Price        20  P/E against its industry
  Growth       20  revenue and profit growth a year
  Issue        10  share of the money that goes to the company (fresh issue)

After listing, for an IPO you hold (out of 100):
  Price vs issue 30, recent trend 30, near its high 20, steadiness 20
"""
from __future__ import annotations
import math
from typing import List, Optional, Sequence


def _clamp(x, lo=0.0, hi=1.0):
    return max(lo, min(hi, x))


def pre_listing(ipo: dict) -> dict:
    parts = []
    sub = ipo.get("sub") or {}
    demand = sub.get("qib") if sub.get("qib") is not None else sub.get("all")
    if demand is not None:
        pts = 30 * _clamp(math.log10(1 + demand) / math.log10(51))
        who = "Big funds" if sub.get("qib") is not None else "Investors"
        parts.append(["Demand (subscription)", round(pts), 30, f"{who} bid {demand:g} times the shares on offer"])
    gmp = ipo.get("gmp")
    if gmp is not None:
        parts.append(["Grey market premium", round(20 * _clamp(gmp / 25)), 20,
                      f"About {gmp:g}% {'above' if gmp >= 0 else 'below'} the price band. Unofficial"])
    pe, ind = ipo.get("pe"), ipo.get("industry_pe")
    if pe and ind:
        ratio = pe / ind
        pts = 20 if ratio <= 0.7 else 0 if ratio >= 1.6 else 20 * (1.6 - ratio) / 0.9
        word = "cheaper than" if ratio < 0.95 else "in line with" if ratio <= 1.1 else "pricier than"
        parts.append(["Price vs peers", round(pts), 20, f"P/E {pe:g} vs industry {ind:g}: {word} listed rivals"])
    rg, pg = ipo.get("revenue_growth"), ipo.get("profit_growth")
    if rg is not None or pg is not None:
        vals = [v for v in (rg, pg) if v is not None]
        avg = sum(vals) / len(vals)
        pts = 20 * _clamp(avg / 30) * (0.5 if pg is not None and pg < 0 else 1)
        bits = [f"revenue {rg:+g}%" if rg is not None else "", f"profit {pg:+g}%" if pg is not None else ""]
        parts.append(["Growth", round(pts), 20, "Yearly " + ", ".join(b for b in bits if b)])
    fresh = ipo.get("fresh_share")
    if fresh is not None:
        parts.append(["Issue quality", round(10 * _clamp(fresh)), 10,
                      f"{round(fresh * 100)}% of the money goes to the company, the rest to selling owners"])
    have = sum(p[2] for p in parts)
    score = round(sum(p[1] for p in parts) / have * 100) if have >= 40 else None
    return {"score": score, "parts": parts, "verdict": verdict(score), "risk": pre_risk(ipo)}


def verdict(score: Optional[int]) -> str:
    if score is None:
        return "Not enough data yet"
    return "Looks strong" if score >= 70 else "Mixed signals" if score >= 50 else "Looks weak"


def pre_risk(ipo: dict) -> int:
    """0 low, 1 moderate, 2 high."""
    pts = 0
    if ipo.get("pe") and ipo.get("industry_pe") and ipo["pe"] / ipo["industry_pe"] > 1.3:
        pts += 1
    if (ipo.get("profit_growth") or 0) < 0:
        pts += 1
    if ipo.get("sme"):
        pts += 1
    if ipo.get("fresh_share") is not None and ipo["fresh_share"] < 0.3:
        pts += 1
    if (ipo.get("gmp") or 0) < 0:
        pts += 1
    sub = ipo.get("sub") or {}
    if sub.get("qib") is not None and sub["qib"] < 1:
        pts += 1
    return 0 if pts == 0 else 1 if pts <= 2 else 2


def hold(prices: Sequence[float], issue: float, high: float, days_listed: int) -> dict:
    ps = [p for p in prices if p]
    if len(ps) < 3:
        return {"score": None, "parts": [], "verdict": "Not enough price history yet", "risk": 1}
    price = ps[-1]
    window = ps[-20:]
    avg = sum(window) / len(window)
    rets = [b / a - 1 for a, b in zip(ps, ps[1:])]
    vol = math.sqrt(sum(r * r for r in rets) / len(rets)) * 100
    vs_issue = (price - issue) / issue * 100
    trend = (price - avg) / avg * 100
    off_high = (high - price) / high * 100 if high else 0
    parts = [
        ["Price vs issue price", round(_clamp(15 + vs_issue, 0, 30)), 30, f"{vs_issue:+.1f}% from the ₹{issue:,.0f} issue price"],
        ["Recent trend", round(_clamp(15 + trend * 5, 0, 30)), 30, "Above its recent average" if trend >= 0 else "Below its recent average"],
        ["Near its high", round(_clamp(20 - off_high * 2, 0, 20)), 20, f"{off_high:.1f}% below its highest price since you bought"],
        ["Steadiness", round(_clamp(20 - vol * 10, 0, 20)), 20, "Calm price moves" if vol < 1 else "Large swings"],
    ]
    score = sum(p[1] for p in parts)
    risk = 2 if vol > 1.6 or (days_listed < 30 and vol > 1) else 1 if vol > 0.8 or days_listed < 30 else 0
    word = "Holding up well" if score >= 70 else "Mixed signals" if score >= 50 else "Losing strength"
    return {"score": score, "parts": parts, "verdict": word, "risk": risk}


def date_alerts(ipo: dict, today: str) -> List[tuple]:
    """(title, body) for each IPO date that falls on today (YYYY-MM-DD)."""
    name = ipo.get("name", "IPO")
    out = []
    if ipo.get("open_date") == today:
        out.append((f"{name} IPO opens today", f"Price band {ipo.get('band', '')}. Closes {ipo.get('close_date', '')}".strip()))
    if ipo.get("close_date") == today:
        out.append((f"Last day to apply for {name}", "Bids close today"))
    if ipo.get("allotment_date") == today:
        out.append((f"{name} allotment today", "Check whether you got shares"))
    if ipo.get("listing_date") == today:
        out.append((f"{name} lists today", "Add it to My stocks to watch it with a stop"))
    return out
