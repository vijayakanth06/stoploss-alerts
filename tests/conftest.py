import pytest
from dataclasses import replace
from pathlib import Path
from stoploss.config import Config
from stoploss.store import Store
from stoploss.rotation import Rotator
from stoploss.notify import Notifier
from stoploss.service import Service
from stoploss.sources.base import Quote, Source, SourceError

# Wed 24 Dec 2026, 11:00 IST
T0 = 1798090200.0


class Clock:
    def __init__(self, t=T0):
        self.t = t
    def __call__(self):
        return self.t


class Feed(Source):
    """A source whose next price per symbol is set by the test."""
    def __init__(self, name, clock):
        super().__init__()
        self.name, self.clock, self.prices, self.down = name, clock, {}, False
    def fetch(self, symbol, exchange="NSE"):
        if self.down:
            raise SourceError("down")
        if symbol not in self.prices:
            raise SourceError("unknown")
        return Quote(symbol, self.prices[symbol], self.clock(), self.name)


@pytest.fixture
def env(tmp_path):
    clock = Clock()
    cfg = Config(host="127.0.0.1", port=0, data_dir=tmp_path, token="t0k", ntfy_server="https://ntfy.example",
                 ntfy_topic="mytopic", telegram_token="", telegram_chat="", tick_seconds=20, candle_minutes=5,
                 sources=[], push_stop_raised=False)
    sent = []
    notifier = Notifier(cfg, send=lambda url, data, headers: sent.append((url, data, headers)))
    a, b = Feed("A", clock), Feed("B", clock)
    svc = Service(cfg, Store(tmp_path / "t.db"), Rotator([a, b], clock), notifier, daily_fetch=None, clock=clock)

    class E:
        pass
    e = E()
    e.clock, e.cfg, e.sent, e.a, e.b, e.svc = clock, cfg, sent, a, b, svc

    def price(sym, p, step=20):
        a.prices[sym] = p
        b.prices[sym] = p
        clock.t += step
        return svc.tick()
    e.price = price
    return e
