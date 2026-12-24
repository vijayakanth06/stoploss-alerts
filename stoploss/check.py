"""Check each price source and your phone alerts from your own server.

    python -m stoploss.check RELIANCE SBIN        # prices from every source
    python -m stoploss.check --suggest RELIANCE   # what Auto would pick
    python -m stoploss.check --alert              # send a test alert to your phone
"""
import sys
import time
from datetime import datetime

from .config import Config
from .market import IST
from .notify import Notifier
from .sources import ALL
from .sources.yahoo import Yahoo, daily_candles
from .advisor import suggest


def main(argv):
    if "--alert" in argv:
        n = Notifier(Config.load())
        if not n.configured:
            print("Set NTFY_TOPIC in .env first (see README).")
            return 1
        print("sent" if n.send("test", "Test alert from Stop-loss alerts", "If you can read this, alerts work.") else "failed, see the message above")
        return 0
    if "--suggest" in argv:
        for sym in [a for a in argv if not a.startswith("--")]:
            s = suggest(daily_candles(Yahoo(), sym.upper()))
            print(f"{sym.upper()}: stop {s.stop_pct}%, target +{s.target_pct}%, break-even after +{s.breakeven_pct}%, tier {s.tiers}\n  {s.why}")
        return 0
    syms = [a.upper() for a in argv if not a.startswith("--")] or ["RELIANCE"]
    ok = True
    for name, cls in ALL.items():
        src = cls()
        for sym in syms:
            try:
                q = src.fetch(sym)
                age = int(time.time() - q.ts)
                print(f"OK    {src.name:15} {sym:10} ₹{q.price:,.2f}  at {datetime.fromtimestamp(q.ts, IST):%d %b %H:%M:%S} IST ({age // 60} min old)")
            except Exception as e:
                ok = False
                print(f"FAIL  {src.name:15} {sym:10} {e}")
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
