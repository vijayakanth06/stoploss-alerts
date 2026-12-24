from stoploss import ipo

STRONG = {"name": "N", "sub": {"all": 31.4, "qib": 58.2}, "gmp": 18, "pe": 28, "industry_pe": 34,
          "revenue_growth": 24, "profit_growth": 31, "fresh_share": 0.7}


def test_strong_ipo_scores_high_and_low_risk():
    r = ipo.pre_listing(STRONG)
    assert r["score"] >= 75 and r["verdict"] == "Looks strong" and r["risk"] == 0
    assert [p[0] for p in r["parts"]] == ["Demand (subscription)", "Grey market premium", "Price vs peers", "Growth", "Issue quality"]


def test_weak_expensive_ipo():
    r = ipo.pre_listing({"gmp": -3, "pe": 61, "industry_pe": 38, "revenue_growth": 9, "profit_growth": -4, "fresh_share": 0.2})
    assert r["score"] < 50 and r["risk"] == 2


def test_missing_data_is_left_out_not_counted_as_zero():
    r = ipo.pre_listing({"pe": 28, "industry_pe": 34, "revenue_growth": 24, "profit_growth": 31})
    assert r["score"] is not None and len(r["parts"]) == 2


def test_too_little_data_gives_no_score():
    r = ipo.pre_listing({"gmp": 10})
    assert r["score"] is None and r["verdict"] == "Not enough data yet"


def test_hold_score_rising_stock():
    prices = [400 + i for i in range(30)]
    r = ipo.hold(prices, issue=400, high=429, days_listed=40)
    assert r["score"] >= 70 and r["risk"] == 0


def test_date_alerts():
    d = {"name": "N", "open_date": "2026-12-24", "close_date": "2026-12-26", "band": "₹268–282"}
    assert ipo.date_alerts(d, "2026-12-24")[0][0] == "N IPO opens today"
    assert ipo.date_alerts(d, "2026-12-26")[0][0] == "Last day to apply for N"
    assert ipo.date_alerts(d, "2026-12-25") == []
