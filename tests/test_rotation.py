import pytest
from stoploss.rotation import Rotator, QuoteFilter
from stoploss.sources.base import Quote, Source, SourceError, RateLimited


class Fake(Source):
    def __init__(self, name, prices=None, fail=None):
        super().__init__()
        self.name, self.prices, self.fail, self.calls = name, prices or {}, fail, 0

    def fetch(self, symbol, exchange="NSE"):
        self.calls += 1
        if self.fail:
            raise self.fail
        return Quote(symbol, self.prices.get(symbol, 100.0), 1000.0, self.name)


class Clock:
    t = 1000.0
    def __call__(self):
        return self.t


def test_round_robin_spreads_calls():
    a, b, c = Fake("A"), Fake("B"), Fake("C")
    r = Rotator([a, b, c], Clock())
    used = [list(r.fetch([("X", "NSE")])[0].values())[0].source for _ in range(6)]
    assert used == ["A", "B", "C", "A", "B", "C"]


def test_failed_source_falls_back_and_cools_down():
    clk = Clock()
    a, b = Fake("A", fail=SourceError("down")), Fake("B")
    r = Rotator([a, b], clk)
    q, log = r.fetch([("X", "NSE")])
    assert q["X"].source == "B" and "A failed" in log[0]
    q, _ = r.fetch([("X", "NSE")])
    assert q["X"].source == "B" and a.calls == 1  # A still waiting
    clk.t += 31
    a.fail = None
    q, _ = r.fetch([("X", "NSE")])
    assert q["X"].source == "A"


def test_backoff_grows_and_rate_limit_waits_longer():
    clk = Clock()
    a = Fake("A", fail=RateLimited("429"))
    r = Rotator([a], clk)
    r.fetch([("X", "NSE")])
    assert r.health["A"].wait_until - clk.t == 120
    clk.t += 121
    r.fetch([("X", "NSE")])
    assert r.health["A"].wait_until - clk.t == 240


def test_all_down_returns_nothing():
    r = Rotator([Fake("A", fail=SourceError("x"))], Clock())
    q, log = r.fetch([("X", "NSE")])
    assert q == {} and "No source answered" in log[-1]


def test_one_bad_symbol_does_not_fail_the_source():
    class Half(Fake):
        def fetch(self, symbol, exchange="NSE"):
            if symbol == "BAD":
                raise SourceError("no such symbol")
            return super().fetch(symbol, exchange)
    r = Rotator([Half("A")], Clock())
    q, _ = r.fetch([("BAD", "NSE"), ("OK", "NSE")])
    assert list(q) == ["OK"] and r.health["A"].failures == 0


def Q(price, ts=1000.0, src="A", sym="X"):
    return Quote(sym, price, ts, src)


def test_filter_drops_stale_and_out_of_order():
    clk = Clock(); clk.t = 1000.0 + 16 * 60
    f = QuoteFilter(clk)
    assert f.check(Q(100))[0] is None
    clk.t = 1000.0
    assert f.check(Q(100, ts=990))[0] == 100
    assert f.check(Q(101, ts=980))[0] is None


def test_big_jump_needs_a_second_source():
    f = QuoteFilter(Clock())
    f.check(Q(100, ts=900))
    assert f.check(Q(88, ts=910, src="A"))[0] is None
    assert f.check(Q(88.5, ts=920, src="B"))[0] == 88.5


def test_same_source_needs_three_checks_in_a_row():
    f = QuoteFilter(Clock())
    f.check(Q(100, ts=900))
    f.check(Q(88, ts=910, src="A"))
    price, why = f.check(Q(88, ts=920, src="A"))
    assert price is None and "holding" in why
    assert f.check(Q(88.2, ts=930, src="A"))[0] == 88.2


def test_same_source_repeating_the_same_old_price_does_not_count():
    f = QuoteFilter(Clock())
    f.check(Q(100, ts=900))
    f.check(Q(88, ts=910, src="A"))
    f.check(Q(88, ts=910, src="A"))
    assert f.check(Q(88, ts=910, src="A"))[0] is None


def test_disagreeing_second_source_discards_bad_tick():
    f = QuoteFilter(Clock())
    f.check(Q(100, ts=900))
    f.check(Q(88, ts=910, src="A"))
    price, why = f.check(Q(100.5, ts=920, src="B"))
    assert price == 100.5 and "ignored" in why
