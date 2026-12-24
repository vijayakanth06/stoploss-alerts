package com.stoploss.core

import kotlin.test.*

class AdvisorTest {
    private fun flat(n: Int, swing: Double) = List(n) { Candle(100 + swing / 2, 100 - swing / 2, 100.0) }
    @Test fun twoAndHalfTimes() {
        val s = Advisor.suggest(flat(60, 2.0))
        assertEquals(5.0, s.stopPct); assertEquals(10.0, s.targetPct); assertEquals(10.0 to 3.0, s.tier)
    }
    @Test fun limits() { assertEquals(3.0, Advisor.suggest(flat(60, 0.4)).stopPct); assertEquals(15.0, Advisor.suggest(flat(60, 10.0)).stopPct) }
    @Test fun newListing() { assertEquals(8.0, Advisor.suggest(flat(10, 1.0)).stopPct) }
    @Test fun noHistory() { assertEquals(7.0, Advisor.suggest(emptyList()).stopPct) }
}

class RotationTest {
    var now = 1000L
    inner class Fake(override val name: String, var fail: SourceError? = null, var price: Double = 100.0) : Source {
        var calls = 0
        override fun fetch(symbol: String, exchange: String): Quote { calls++; fail?.let { throw it }; return Quote(symbol, price, now, name) }
    }
    @Test fun roundRobin() {
        val r = Rotator(listOf(Fake("A"), Fake("B"), Fake("C"))) { now }
        val used = List(6) { r.fetch(listOf("X" to "NSE")).first.getValue("X").source }
        assertEquals(listOf("A", "B", "C", "A", "B", "C"), used)
    }
    @Test fun fallbackAndRest() {
        val a = Fake("A", SourceError("down")); val b = Fake("B")
        val r = Rotator(listOf(a, b)) { now }
        assertEquals("B", r.fetch(listOf("X" to "NSE")).first.getValue("X").source)
        r.fetch(listOf("X" to "NSE")); assertEquals(1, a.calls)
        now += 31; a.fail = null
        assertEquals("A", r.fetch(listOf("X" to "NSE")).first.getValue("X").source)
    }
    @Test fun rateLimitRestsLonger() {
        val r = Rotator(listOf(Fake("A", RateLimited("429")))) { now }
        r.fetch(listOf("X" to "NSE")); assertEquals(now + 120, r.health.getValue("A").waitUntil)
    }
    private fun q(p: Double, ts: Long, s: String = "A") = Quote("X", p, ts, s)
    @Test fun filter() {
        val f = QuoteFilter { now }
        assertEquals(100.0, f.check(q(100.0, 990)))
        assertNull(f.check(q(101.0, 980)))
        assertNull(f.check(q(88.0, 995, "A")))
        assertEquals(88.5, f.check(q(88.5, 996, "B")))
    }
    @Test fun badTickDropped() {
        val f = QuoteFilter { now }
        f.check(q(100.0, 990)); f.check(q(88.0, 991, "A"))
        assertEquals(100.5, f.check(q(100.5, 992, "B")))
    }
    @Test fun sameSourceThreeTimes() {
        val f = QuoteFilter { now }
        f.check(q(100.0, 990)); f.check(q(88.0, 991)); assertNull(f.check(q(88.0, 992))); assertEquals(88.1, f.check(q(88.1, 993)))
    }
    @Test fun stale() { now = 5000; assertNull(QuoteFilter { now }.check(q(100.0, 1000))) }
    @Test fun candles() {
        val c = CandleCloser(5)
        assertNull(c.add("X", 600, 10.0)); assertNull(c.add("X", 700, 9.0)); assertEquals(9.0, c.add("X", 900, 11.0))
    }
}

class SourcesTest {
    @Test fun yahoo() {
        val q = Yahoo.parse("RELIANCE", """{"chart":{"result":[{"meta":{"currency":"INR","regularMarketPrice":1262.4,"regularMarketTime":1798090000}}]}}""")
        assertEquals(1262.4, q.price); assertEquals(1798090000L, q.ts)
        val d = Yahoo.parseDaily(""""quote":[{"high":[10.0,11.5,null],"low":[9.0,10.0,null],"close":[9.5,11.0,null],"open":[1,2,3]}]""")
        assertEquals(2, d.size)
        assertFailsWith<SourceError> { Yahoo.parse("Z", """{"chart":{"result":null,"error":{"code":"Not Found"}}}""") }
    }
    @Test fun nse() {
        val q = Nse.parse("SBIN", """{"metadata":{"lastUpdateTime":"24-Dec-2026 10:15:30"},"priceInfo":{"lastPrice":801.35}}""")
        assertEquals(801.35, q.price); assertEquals(1798087530L, q.ts)
    }
    @Test fun google() {
        val q = GoogleFinance.parse("INFY", """<div data-last-price="1612.05" data-last-normal-market-timestamp="1798090100">""")
        assertEquals(1612.05, q.price)
        assertFailsWith<SourceError> { GoogleFinance.parse("INFY", "<html></html>") }
    }
}

class MarketTest {
    private val thu11 = 1798090200L // Thu 24 Dec 2026 11:00 IST
    @Test fun hours() {
        assertTrue(Market.isOpen(thu11)); assertFalse(Market.isOpen(thu11 + 6 * 3600))
        assertFalse(Market.isOpen(thu11 + 2 * 86400)) // Saturday
    }
    @Test fun nextOpen() {
        assertEquals(thu11, Market.nextOpen(thu11))
        val fri16 = thu11 + 86400 + 5 * 3600
        assertEquals(thu11 + 4 * 86400 - (11 * 3600 - 9 * 3600 - 15 * 60), Market.nextOpen(fri16)) // Monday 9:15
    }
}

class IpoTest {
    @Test fun strong() {
        val r = IpoScore.preListing(Ipo("N", qib = 58.2, overall = 31.4, gmp = 18.0, pe = 28.0, industryPe = 34.0, revenueGrowth = 24.0, profitGrowth = 31.0, freshShare = 0.7))
        assertTrue(r.score!! >= 75); assertEquals("Looks strong", r.verdict); assertEquals(0, r.risk)
    }
    @Test fun weak() {
        val r = IpoScore.preListing(Ipo("B", gmp = -3.0, pe = 61.0, industryPe = 38.0, revenueGrowth = 9.0, profitGrowth = -4.0, freshShare = 0.2))
        assertTrue(r.score!! < 50); assertEquals(2, r.risk)
    }
    @Test fun tooLittle() { assertNull(IpoScore.preListing(Ipo("X", gmp = 10.0)).score) }
    @Test fun hold() { assertTrue(IpoScore.hold(List(30) { 400.0 + it }, 400.0, 429.0, 40).score!! >= 70) }
    @Test fun dates() {
        val i = Ipo("N", openDate = "2026-12-24", closeDate = "2026-12-26")
        assertEquals("N IPO opens today", IpoScore.dateAlerts(i, "2026-12-24")[0].first)
        assertTrue(IpoScore.dateAlerts(i, "2026-12-25").isEmpty())
    }
}

class OnlineParseTest {
    @Test fun search() {
        val hits = Yahoo.parseSearch("""{"quotes":[
          {"symbol":"RELIANCE.NS","shortname":"RELIANCE INDUSTRIES","longname":"Reliance Industries Limited","quoteType":"EQUITY","exchange":"NSI"},
          {"symbol":"RELIANCE.BO","shortname":"RELIANCE INDS.","quoteType":"EQUITY","exchange":"BSE"},
          {"symbol":"RIGD.IL","shortname":"RELIANCE GDR","quoteType":"EQUITY","exchange":"IOB"},
          {"symbol":"0P0000XVZJ.BO","shortname":"Reliance fund","quoteType":"MUTUALFUND","exchange":"BSE"}]}""")
        assertEquals(listOf(Yahoo.Hit("RELIANCE", "NSE", "Reliance Industries Limited"), Yahoo.Hit("RELIANCE", "BSE", "RELIANCE INDS.")), hits)
    }
    @Test fun prevClose() {
        val q = Yahoo.parse("X", """{"meta":{"regularMarketPrice":110.0,"regularMarketTime":5,"chartPreviousClose":100.0}}""")
        assertEquals(100.0, q.prevClose)
    }
    @Test fun nseIpos() {
        val list = Nse.parseIpos("""[{"symbol":"NWFOODS","companyName":"Northwind Foods Limited","series":"EQ","issueStartDate":"22-Dec-2026",
          "issueEndDate":"26-Dec-2026","issuePrice":"Rs.268 to Rs.282","noOfTime":"31.42"},
          {"symbol":"TINY","companyName":"Tiny Tech Limited","series":"SME","issueStartDate":"29-Dec-2026","issueEndDate":"31-Dec-2026","issuePrice":"Rs.95","noOfTime":"-"}]""")
        assertEquals(2, list.size)
        assertEquals(Ipo("Northwind Foods Limited", "₹268–282", null, "2026-12-22", "2026-12-26", overall = 31.42, symbol = "NWFOODS"), list[0])
        assertTrue(list[1].sme); assertEquals("₹95", list[1].band); assertNull(list[1].overall)
        assertEquals(1, Nse.parseIpos("""{"data":[{"companyName":"A","issuePrice":"Rs 10 - 12"}]}""").size)
    }
}
