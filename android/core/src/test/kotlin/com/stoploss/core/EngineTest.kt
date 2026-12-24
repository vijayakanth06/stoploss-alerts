package com.stoploss.core

import kotlin.test.*

class EngineTest {
    private fun pos(stop: Double = 5.0, buy: Double = 1000.0, rule: Rule? = null) = Position.new("TEST", buy, rule ?: Rule(stop))
    private fun kinds(e: List<Event>) = e.map { it.kind }

    @Test fun initialStop() { val p = pos(); assertEquals(950.0, p.stop) }
    @Test fun trails() { val p = pos(); update(p, 1200.0); assertEquals(1140.0, p.stop) }
    @Test fun neverDown() { val p = pos(); update(p, 1200.0); update(p, 1150.0); assertEquals(1140.0, p.stop) }
    @Test fun workedExample() {
        val p = pos()
        listOf(1100.0, 1200.0, 1150.0).forEach { assertFalse(Kind.STOP_HIT in kinds(update(p, it))) }
        assertTrue(Kind.STOP_HIT in kinds(update(p, 1138.0))); assertTrue(p.hit)
        assertTrue(update(p, 1000.0).isEmpty())
    }
    @Test fun fixedMode() { val p = pos(rule = Rule(5.0, Mode.FIXED)); update(p, 1500.0); assertEquals(950.0, p.stop) }
    @Test fun nearOnce() {
        val p = pos()
        assertEquals(listOf(Kind.NEAR_STOP), kinds(update(p, 958.0)))
        assertTrue(update(p, 957.0).isEmpty())
        update(p, 1000.0)
        assertEquals(listOf(Kind.NEAR_STOP), kinds(update(p, 958.0)))
    }
    @Test fun targetOnce() {
        val p = pos(rule = Rule(5.0, targetPct = 20.0))
        assertFalse(Kind.TARGET in kinds(update(p, 1190.0)))
        assertTrue(Kind.TARGET in kinds(update(p, 1200.0)))
        assertFalse(Kind.TARGET in kinds(update(p, 1250.0)))
    }
    @Test fun breakEven() {
        val p = pos(rule = Rule(8.0, breakevenPct = 5.0))
        update(p, 1040.0); assertEquals(956.8, p.stop)
        update(p, 1050.0); assertEquals(1000.0, p.stop)
    }
    @Test fun tiers() {
        val p = pos(rule = Rule(8.0, tiers = listOf(30.0 to 3.0, 15.0 to 5.0)))
        update(p, 1100.0); assertEquals(1012.0, p.stop)
        update(p, 1150.0); assertEquals(1092.5, p.stop)
        update(p, 1300.0); assertEquals(1261.0, p.stop)
    }
    @Test fun editMayLower() {
        val p = pos(); update(p, 1200.0)
        applyEdit(p, 1000.0, Rule(10.0), null); assertEquals(1080.0, p.stop)
    }
    @Test fun retuneNeverLowers() {
        val p = pos(); update(p, 1200.0)
        retune(p, Rule(9.0)); assertEquals(1140.0, p.stop)
        retune(p, Rule(3.0)); assertEquals(1164.0, p.stop)
    }
    @Test fun rearmAfterHit() {
        val p = pos(); update(p, 900.0); rearm(p, 820.0)
        assertFalse(p.hit); assertEquals(779.0, p.stop)
    }
    @Test fun money() {
        val p = Position.new("T", 1000.0, Rule(5.0), 10.0)
        assertEquals(-500.0, p.moneyAtStop()); update(p, 1200.0); assertEquals(1400.0, p.moneyAtStop())
    }
    @Test fun rupees() {
        assertEquals("₹1,23,456.70", inr(123456.7)); assertEquals("₹950.00", inr(950.0)); assertEquals("₹1,000.00", inr(999.999))
    }
}
