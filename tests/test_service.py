import json
import pytest
from stoploss.service import BadInput
from conftest import T0


def add(env, **kw):
    d = {"symbol": "sbin", "buy": 1000, "stop_pct": 5, "mode": "trail"}
    d.update(kw)
    return env.svc.add(d)


def test_add_validates_input(env):
    with pytest.raises(BadInput):
        add(env, symbol="not a symbol!")
    with pytest.raises(BadInput):
        add(env, buy="")
    with pytest.raises(BadInput):
        add(env, stop_pct=120)
    r = add(env)
    assert r["symbol"] == "SBIN" and r["pos"]["stop"] == 950.0


def test_full_cycle_trails_then_alerts_phone(env):
    add(env)
    env.price("SBIN", 1000)
    env.price("SBIN", 1040)
    env.price("SBIN", 1080)
    env.price("SBIN", 1100)
    p = env.svc.snapshot()["positions"][0]
    assert p["stop"] == 1045.0 and p["high"] == 1100
    env.price("SBIN", 1060)
    env.price("SBIN", 1044)
    p = env.svc.snapshot()["positions"][0]
    assert p["state"] == "hit"
    pushed = [json.loads(d) for _, d, _ in env.sent]
    assert pushed[-1]["title"] == "SBIN fell below your stop" and pushed[-1]["priority"] == 5
    assert pushed[-1]["topic"] == "mytopic"
    kinds = [e["kind"] for e in env.svc.snapshot()["events"]]
    assert "stop_hit" in kinds and "stop_raised" in kinds
    assert not any(x["tags"] == ["arrow_up"] for x in pushed)  # stop raised stays in the app only


def test_bad_tick_from_one_source_never_moves_stop_or_alerts(env):
    add(env)
    env.price("SBIN", 1000)
    env.a.prices["SBIN"] = 880  # a wrong price from source A only
    env.b.prices["SBIN"] = 1001
    env.clock.t += 20
    env.svc.tick()  # A is asked: held
    env.clock.t += 20
    env.svc.tick()  # B disagrees: bad price dropped
    p = env.svc.snapshot()["positions"][0]
    assert p["state"] == "active" and p["price"] == 1001
    assert not env.sent


def test_closed_market_does_nothing(env):
    add(env)
    env.clock.t = T0 + 6 * 3600  # 17:00 IST
    env.a.prices["SBIN"] = 500
    assert env.svc.tick() is False


def test_close_only_waits_for_candle_close(env):
    add(env, close_only=True, stop_pct=3)  # stop 970
    env.clock.t = T0 - 20  # 10:59:40, so the next price starts a fresh 5-min candle at 11:00
    env.price("SBIN", 1000)
    env.price("SBIN", 960)  # a dip inside the candle
    assert env.svc.snapshot()["positions"][0]["state"] == "active"
    env.price("SBIN", 990)
    env.price("SBIN", 990, step=300)  # new candle: previous close 990 is above the stop
    assert env.svc.snapshot()["positions"][0]["state"] == "active"
    env.price("SBIN", 965)
    env.price("SBIN", 966, step=300)  # previous candle closed at 965, below 970
    assert env.svc.snapshot()["positions"][0]["state"] == "hit"


def test_edit_delete_rearm(env):
    r = add(env, qty=10)
    env.price("SBIN", 900)  # a 10% drop: held until the second source agrees
    assert env.svc.snapshot()["positions"][0]["state"] == "active"
    env.price("SBIN", 900)
    assert env.svc.snapshot()["positions"][0]["state"] == "hit"
    env.svc.rearm(r["id"])
    p = env.svc.snapshot()["positions"][0]
    assert p["state"] == "active" and p["stop"] == 855.0
    env.svc.edit(r["id"], {"buy": 1000, "qty": 10, "stop_pct": 8, "mode": "trail", "target_pct": 20})
    p = env.svc.snapshot()["positions"][0]
    assert p["rule"]["stop_pct"] == 8 and p["rule"]["target_pct"] == 20
    env.svc.delete(r["id"])
    assert env.svc.snapshot()["positions"] == []


def test_target_and_break_even(env):
    add(env, stop_pct=8, target_pct=10, breakeven_pct=5)
    env.price("SBIN", 1000)
    env.price("SBIN", 1050)
    assert env.svc.snapshot()["positions"][0]["stop"] == 1000.0
    env.price("SBIN", 1100)
    titles = [json.loads(d)["title"] for _, d, _ in env.sent]
    assert "SBIN reached your +10% target" in titles


def test_daily_summary_and_ipo_alerts(env):
    add(env)
    env.svc.save_ipo({"name": "Northwind Foods", "open_date": "2026-12-24", "close_date": "2026-12-26", "band": "₹268–282"})
    env.svc.daily(T0)  # 11:00
    titles = [json.loads(d)["title"] for _, d, _ in env.sent]
    assert "Northwind Foods IPO opens today" in titles
    env.svc.daily(T0)  # only once a day
    assert len(env.sent) == 1
    env.svc.daily(T0 + 4.6 * 3600)  # 15:36
    last = json.loads(env.sent[-1][1])
    assert last["title"].startswith("Today's close") and "SBIN" in last["message"]


def test_auto_retune_uses_suggestion_and_keeps_stop(env):
    from stoploss.advisor import Candle
    env.svc.daily_fetch = lambda s, e: [Candle(101, 99, 100)] * 60  # 2% daily swing -> 5%
    r = add(env, auto=True, stop_pct=7, target_pct=14)
    env.svc.retune_auto()
    p = env.svc.snapshot()["positions"][0]
    assert p["rule"]["stop_pct"] == 5.0 and p["rule"]["target_pct"] == 10.0 and p["rule"]["breakeven_pct"] is None
    assert "2.0%" in p["why"]


def test_snapshot_shows_ipo_insight(env):
    r = add(env, symbol="KAVERI", buy=400, ipo_issue=400, listed_on="2026-12-12")
    for x in range(5):
        env.price("KAVERI", 400 + x * 3)
    p = env.svc.snapshot()["positions"][0]
    assert p["insight"]["score"] is not None and p["ipo"]["issue"] == 400


def test_ipo_save_and_score(env):
    i = env.svc.save_ipo({"name": "N", "gmp": "18", "pe": "28", "industry_pe": "34", "revenue_growth": "24",
                          "profit_growth": "31", "fresh_share": "70", "sub": {"all": "31.4", "qib": "58.2"}})
    s = env.svc.snapshot()["ipos"][0]
    assert s["fresh_share"] == 0.7 and s["insight"]["verdict"] == "Looks strong"
    with pytest.raises(BadInput):
        env.svc.save_ipo({"name": "X", "open_date": "26/12/2026"})


def test_undo_remove_keeps_stop_and_history(env):
    r = add(env)
    env.price("SBIN", 1000)
    env.price("SBIN", 1040)
    before = env.svc.snapshot()["positions"][0]
    env.svc.delete(r["id"])
    assert env.svc.snapshot()["positions"] == []
    env.svc.restore(r["id"])
    after = env.svc.snapshot()["positions"][0]
    assert after["stop"] == before["stop"] == 988.0 and len(after["history"]) == 2
    env.svc.delete(r["id"])
    env.clock.t += 601
    env.svc.daily()
    with pytest.raises(KeyError):
        env.svc.restore(r["id"])
