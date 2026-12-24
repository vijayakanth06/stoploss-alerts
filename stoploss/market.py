"""NSE market hours in IST. Holidays come from holidays.txt (one YYYY-MM-DD per line)."""
from __future__ import annotations
from datetime import datetime, time, timedelta, timezone, date
from pathlib import Path
from typing import Iterable, Set

IST = timezone(timedelta(hours=5, minutes=30))
OPEN, CLOSE = time(9, 15), time(15, 30)


def load_holidays(path: Path) -> Set[date]:
    out: Set[date] = set()
    if path.exists():
        for line in path.read_text().splitlines():
            line = line.split("#", 1)[0].strip()
            if line:
                out.add(date.fromisoformat(line))
    return out


def now_ist() -> datetime:
    return datetime.now(IST)


def is_trading_day(d: date, holidays: Iterable[date] = ()) -> bool:
    return d.weekday() < 5 and d not in set(holidays)


def is_open(t: datetime, holidays: Iterable[date] = ()) -> bool:
    t = t.astimezone(IST)
    return is_trading_day(t.date(), holidays) and OPEN <= t.time() <= CLOSE
