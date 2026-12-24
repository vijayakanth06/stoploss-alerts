from stoploss.engine import Rule, Position, update, apply_edit, rearm


def pos(buy=1000.0, **rule):
    return Position.new(symbol="TEST", buy=buy, rule=Rule(**{"stop_pct": 5.0, **rule}))


def kinds(events):
    return [e.kind for e in events]


def test_initial_stop_is_below_buy_price():
    p = pos()
    assert p.stop == 950.0
    assert p.high == 1000.0


def test_stop_trails_the_highest_price():
    p = pos()
    update(p, 1200.0)
    assert p.high == 1200.0
    assert p.stop == 1140.0


def test_stop_never_moves_down():
    p = pos()
    update(p, 1200.0)
    update(p, 1150.0)
    assert p.stop == 1140.0
    update(p, 1145.0)
    assert p.stop == 1140.0


def test_worked_example_from_the_plan_alerts_at_1138():
    p = pos()
    for price in (1100, 1200, 1150):
        assert "stop_hit" not in kinds(update(p, float(price)))
    ev = update(p, 1138.0)
    assert "stop_hit" in kinds(ev)
    assert p.state == "hit"


def test_price_equal_to_stop_counts_as_hit():
    p = pos()
    assert "stop_hit" in kinds(update(p, 950.0))


def test_no_more_events_after_hit_until_rearmed():
    p = pos()
    update(p, 900.0)
    assert update(p, 800.0) == []
    rearm(p, 820.0)
    assert p.state == "active"
    assert p.high == 820.0
    assert p.stop == 779.0


def test_fixed_mode_does_not_trail():
    p = pos(mode="fixed")
    update(p, 1500.0)
    assert p.stop == 950.0


def test_near_stop_warning_fires_once_then_resets():
    p = pos()
    ev = update(p, 958.0)  # 0.84% above 950
    assert kinds(ev) == ["near_stop"]
    assert update(p, 957.0) == []
    update(p, 1000.0)  # far away again resets
    assert kinds(update(p, 958.0)) == ["near_stop"]


def test_profit_target_alert_fires_once():
    p = pos(target_pct=20.0)
    assert "target" not in kinds(update(p, 1190.0))
    assert "target" in kinds(update(p, 1200.0))
    assert "target" not in kinds(update(p, 1250.0))


def test_break_even_lock_raises_stop_to_buy_price():
    p = pos(stop_pct=8.0, breakeven_pct=5.0)
    update(p, 1040.0)
    assert p.stop == round(1040 * 0.92, 2)  # 956.8, not locked yet
    update(p, 1050.0)
    assert p.stop == 1000.0  # 1050*0.92=966 < buy, so lock lifts it to buy


def test_break_even_never_lowers_a_higher_trailing_stop():
    p = pos(stop_pct=5.0, breakeven_pct=5.0)
    update(p, 1300.0)
    assert p.stop == 1235.0


def test_tighter_stop_as_profit_grows():
    p = pos(stop_pct=8.0, tiers=[(15.0, 5.0), (30.0, 3.0)])
    update(p, 1100.0)
    assert p.stop == 1012.0  # 8% below 1100
    update(p, 1150.0)
    assert p.stop == 1092.5  # 15% gain reached, so 5%
    update(p, 1300.0)
    assert p.stop == 1261.0  # 30% gain reached, so 3%


def test_tiers_given_in_any_order_use_the_tightest_reached():
    p = pos(stop_pct=8.0, tiers=[(30.0, 3.0), (15.0, 5.0)])
    update(p, 1150.0)
    assert p.stop == 1092.5


def test_stop_raised_event_only_for_meaningful_moves():
    p = pos()
    assert "stop_raised" not in kinds(update(p, 1005.0))  # stop +0.5%
    assert "stop_raised" in kinds(update(p, 1020.0))  # stop 969 vs 950 = +2%


def test_edit_recalculates_and_may_lower_stop_on_user_request():
    p = pos()
    update(p, 1200.0)
    apply_edit(p, buy=1000.0, rule=Rule(stop_pct=10.0))
    assert p.stop == 1080.0


def test_edit_clears_hit_if_price_is_now_above_new_stop():
    p = pos()
    update(p, 1200.0)
    update(p, 1130.0)
    assert p.state == "hit"
    apply_edit(p, buy=1000.0, rule=Rule(stop_pct=10.0))
    assert p.state == "active"


def test_money_at_stop_uses_quantity():
    p = Position.new(symbol="T", buy=1000.0, qty=10, rule=Rule(stop_pct=5.0))
    assert p.money_at_stop() == -500.0
    update(p, 1200.0)
    assert p.money_at_stop() == 1400.0


def test_round_trip_dict():
    p = pos(target_pct=20.0, breakeven_pct=5.0, tiers=[(15.0, 5.0)], close_only=True)
    update(p, 1100.0)
    q = Position.from_dict(p.to_dict())
    assert q.to_dict() == p.to_dict()


def test_auto_retune_never_lowers_stop():
    from stoploss.engine import retune
    p = pos()
    update(p, 1200.0)  # stop 1140
    retune(p, Rule(stop_pct=9.0))  # wider rule would give 1092
    assert p.stop == 1140.0 and p.rule.stop_pct == 9.0
    retune(p, Rule(stop_pct=3.0))  # tighter rule raises it
    assert p.stop == 1164.0
