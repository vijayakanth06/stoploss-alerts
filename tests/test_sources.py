import json
from pathlib import Path
import pytest
from stoploss.sources import yahoo, nse, google
from stoploss.sources.base import SourceError

F = Path(__file__).parent / "fixtures"


def test_yahoo_parse():
    q = yahoo.parse("RELIANCE", json.loads((F / "yahoo_chart.json").read_text()))
    assert (q.price, q.ts, q.source) == (1262.4, 1798090000.0, "Yahoo Finance")


def test_yahoo_error_reply():
    with pytest.raises(SourceError, match="No data found"):
        yahoo.parse("ZZZ", json.loads((F / "yahoo_error.json").read_text()))


def test_yahoo_daily_skips_gaps():
    c = yahoo.parse_daily(json.loads((F / "yahoo_chart.json").read_text()))
    assert len(c) == 3 and c[-1].close == 1275.0


def test_nse_parse_uses_ist_time():
    q = nse.parse("SBIN", json.loads((F / "nse_quote.json").read_text()))
    assert q.price == 801.35
    assert q.ts == 1798087530.0  # 24 Dec 2026 10:15:30 IST


def test_google_parse():
    q = google.parse("INFY", (F / "google_quote.html").read_text())
    assert (q.price, q.ts) == (1612.05, 1798090100.0)


def test_google_changed_page():
    with pytest.raises(SourceError):
        google.parse("INFY", "<html>new design</html>")
