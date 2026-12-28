package com.stoploss.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** New-high alert: the highest price since you added the stock, told at most once per 5% step up. */
class NewHighTest {
    private fun highs(p: Position, prices: List<Double>) = prices.flatMap { update(p, it) }.filter { it.kind == Kind.NEW_HIGH }

    @Test fun steadyClimbAlertsOncePerFivePercentStep() {
        val p = Position.new("TCS", 1000.0, Rule(8.0))
        val climb = (1..20).map { 1000.0 * (1 + it / 100.0) }          // 1010, 1020, ... 1200, 1% a step
        val e = highs(p, climb)
        assertEquals(listOf("TCS: new high ₹1,050.00", "TCS: new high ₹1,110.00", "TCS: new high ₹1,170.00"), e.map { it.title })
    }

    @Test fun riseUnderFivePercentIsQuiet() {
        val p = Position.new("TCS", 1000.0, Rule(8.0))
        assertTrue(highs(p, listOf(1010.0, 1030.0, 1049.0)).isEmpty())
    }

    @Test fun backToAnOldHighDoesNotRepeat() {
        val p = Position.new("TCS", 1000.0, Rule(8.0))
        assertEquals(1, highs(p, listOf(1060.0, 1000.0, 1060.0, 1061.0, 1090.0)).size)
    }

    @Test fun bodySaysGainAndStop() {
        val p = Position.new("TCS", 1000.0, Rule(8.0))
        val e = highs(p, listOf(1060.0)).single()
        assertEquals("Up 6.0% since you bought. Stop now ₹975.20", e.body)
    }

    @Test fun targetOnTheSameTickTakesItsPlace() {
        val p = Position.new("TCS", 1000.0, Rule(8.0, targetPct = 10.0))
        val e = update(p, 1100.0).map { it.kind }
        assertTrue(Kind.TARGET in e); assertTrue(Kind.NEW_HIGH !in e)
        assertTrue(highs(p, listOf(1120.0)).isEmpty())               // the 1,100 peak counts as told
        assertEquals(1, highs(p, listOf(1160.0)).size)
    }

    @Test fun watchAgainStartsFromTheNewPrice() {
        val p = Position.new("TCS", 1000.0, Rule(5.0))
        update(p, 1200.0); update(p, 1100.0); assertTrue(p.hit)
        rearm(p, 1100.0)
        assertTrue(highs(p, listOf(1150.0)).isEmpty())                // under 5% above 1,100
        assertEquals(1, highs(p, listOf(1160.0)).size)
    }

    @Test fun afterHoursPriceIsShownButNotJudged() {
        val now = 1_798_120_000L                                     // 28 Dec 2026, 7:16 PM IST
        val close = Quote("INFY", 1650.0, now - 4 * 3600, "Yahoo Finance")   // the 3:30 PM close
        assertEquals(null, QuoteFilter { now }.check(close))            // too old to judge a stop on
        assertTrue(QuoteFilter.showable(close, now))                    // but fine to show as the last price
        assertTrue(!QuoteFilter.showable(close.copy(ts = now - 5 * 86400), now))
        assertTrue(!QuoteFilter.showable(close.copy(price = 0.0), now))
    }

    @Test fun subscriptionRoundedToTwoPlaces() {
        val g = Groww.parse("""{"ipoCompanyListingOrderMap":{"ACTIVE":[{"growwShortName":"A","totalSubscriptionRate":34.4622641509434}]}}""")
        assertEquals(34.46, g.open.single().overall)
        assertEquals(3.21, Nse.parseIpos("""[{"companyName":"B","noOfTime":"3.2149x"}]""").single().overall)
    }
}
