from stoploss.advisor import Candle, atr_pct, suggest


def flat(n, swing, price=100.0):
    return [Candle(price + swing / 2, price - swing / 2, price) for _ in range(n)]


def test_atr_of_steady_swing():
    assert round(atr_pct(flat(20, 2.0)), 3) == 2.0


def test_suggestion_is_2_5_times_daily_swing():
    s = suggest(flat(60, 2.0))
    assert s.stop_pct == 5.0 and s.target_pct == 10.0 and s.breakeven_pct == 5.0
    assert s.tiers == [(10.0, 3.0)]
    assert "2.0%" in s.why


def test_limits():
    assert suggest(flat(60, 0.4)).stop_pct == 3.0
    assert suggest(flat(60, 10.0)).stop_pct == 15.0


def test_new_listing_gets_at_least_8():
    assert suggest(flat(10, 1.0)).stop_pct == 8.0


def test_no_history_falls_back():
    s = suggest([])
    assert s.stop_pct == 7.0 and s.atr_pct is None
