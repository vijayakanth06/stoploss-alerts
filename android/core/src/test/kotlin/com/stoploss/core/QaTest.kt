package com.stoploss.core

import kotlin.test.*
import java.time.ZonedDateTime

/** Independent tester's edge cases from build 6, kept as regression tests (former BUG_ cases now pass). */
class QaTest {
    private var now = 1_766_550_000L // fake clock
    private fun f() = QuoteFilter { now }
    private fun q(p: Double, src: String = "Yahoo Finance", ts: Long = now) = Quote("X", p, ts, src)
    private val srcs = listOf("Yahoo Finance", "NSE website", "Google Finance")

    // ---------- price filter ----------
    @Test fun gapDownConfirmedBySecondSource() {
        val fl = f(); fl.check(q(1000.0))
        now += 20; assertNull(fl.check(q(920.0, srcs[1])))           // held
        now += 20; assertEquals(921.0, fl.check(q(921.0, srcs[2])))  // second source agrees -> accepted after ~40 s
    }

    /** BUG: a steady crash (>5% jump, then >1% further fall every check) is never accepted, so no stop alert. */
    @Test fun fallingKnifeAlerts() {
        val fl = f(); fl.check(q(1000.0))
        val p = Position.new("X", 1000.0, Rule(5.0)); update(p, 1000.0)
        var price = 1000.0; var accepted = 0; var hit = false
        for (k in 0 until 30) {           // opens 7% down, then keeps falling 1.5% every 20 s for 10 minutes
            price *= if (k == 0) 0.93 else 0.985; now += 20
            val a = fl.check(q(price, srcs[k % 3])) ?: continue
            accepted++; if (Kind.STOP_HIT in update(p, a).map { it.kind }) hit = true
        }
        println("falling knife: final price ${"%.0f".format(price)} (-${"%.0f".format(100 - price / 10)}%), accepted=$accepted, hit=$hit")
        assertTrue(hit, "stop at 950 was never alerted although price fell to ${"%.0f".format(price)}")
    }

    /** Same, but only ONE source works (others resting): a big gap down needs 3 same-source repeats within 1%. */
    @Test fun gapDownSingleSourceSlowlyDrifting() {
        val fl = f(); fl.check(q(1000.0))
        val got = (1..6).map { now += 20; fl.check(q(900.0 - it * 10, srcs[0])) }   // 890, 880, ... each 1.1% apart
        println("single source drifting down: $got")
        assertTrue(got.any { it != null }, "no price accepted in 2 minutes of a falling single source")
    }

    @Test fun badTickIgnored() {
        val fl = f(); fl.check(q(1000.0)); now += 20
        assertNull(fl.check(q(0.01, srcs[1]))); now += 20
        assertEquals(1001.0, fl.check(q(1001.0, srcs[2])))
    }
    @Test fun stalePriceDropped() { val fl = f(); assertNull(fl.check(q(1000.0, ts = now - 16 * 60))) }
    @Test fun olderThanLastDropped() { val fl = f(); fl.check(q(1000.0)); assertNull(fl.check(q(999.0, ts = now - 5))) }

    @Test fun firstPriceZeroDropped() { assertNull(f().check(q(0.0))) }
    @Test fun firstPriceFarFromYesterdayHeld() {
        val fl = f()
        assertNull(fl.check(Quote("X", 10.0, now, srcs[0], prevClose = 1000.0)))   // 99% off yesterday: held
        now += 20; assertEquals(1002.0, fl.check(q(1002.0, srcs[1])))              // a normal price is taken
        val g = f(); assertEquals(990.0, g.check(Quote("X", 990.0, now, srcs[0], prevClose = 1000.0)))
    }

    // ---------- engine ----------
    @Test fun breakEvenZeroRefused() {
        assertFailsWith<IllegalArgumentException> { Rule(7.0, breakevenPct = 0.0) }
        assertFailsWith<IllegalArgumentException> { Rule(7.0, breakevenPct = -2.0) }
    }
    @Test fun negativeTargetRefused() {
        assertFailsWith<IllegalArgumentException> { Rule(5.0, targetPct = -5.0) }
    }
    @Test fun zeroOrNegativePriceIgnored() {
        val p = Position.new("X", 1000.0, Rule(5.0))
        assertTrue(update(p, -1.0).isEmpty(), "engine accepted a negative price and fired an alert")
    }
    @Test fun gapThroughStopAlertsAtGapPrice() {
        val p = Position.new("X", 1000.0, Rule(5.0)); update(p, 1100.0)
        val e = update(p, 800.0); assertTrue(Kind.STOP_HIT in e.map { it.kind }); assertTrue(p.hit)
        assertTrue(update(p, 700.0).isEmpty())
    }
    @Test fun riseThenFall() {
        val p = Position.new("X", 100.0, Rule(10.0))
        listOf(110.0, 125.0, 140.0, 133.0, 130.0).forEach { assertFalse(Kind.STOP_HIT in update(p, it).map { it.kind }) }
        assertEquals(126.0, p.stop); assertTrue(Kind.STOP_HIT in update(p, 126.0).map { it.kind })
    }
    @Test fun breakEvenThenTighterTogether() {
        val p = Position.new("X", 1000.0, Rule(8.0, breakevenPct = 4.0, tiers = listOf(16.0 to 4.8)))
        update(p, 1030.0); assertEquals(947.6, p.stop)
        update(p, 1040.0); assertEquals(1000.0, p.stop)   // break-even lock
        update(p, 1160.0); assertEquals(1104.32, p.stop)  // tighter 4.8%
        update(p, 1120.0); assertEquals(1104.32, p.stop)  // never down
    }
    @Test fun tierLowerThanDefaultIgnoredIfWider() {
        val p = Position.new("X", 1000.0, Rule(5.0, tiers = listOf(10.0 to 9.0))); update(p, 1200.0); assertEquals(1140.0, p.stop)
    }
    @Test fun fixedModeIgnoresBreakEvenUntilTrue() {
        val p = Position.new("X", 1000.0, Rule(5.0, Mode.FIXED, breakevenPct = 5.0)); update(p, 1060.0); assertEquals(1000.0, p.stop)
    }
    @Test fun rearmUsesBaseStopOnly() {
        val p = Position.new("X", 1000.0, Rule(10.0, tiers = listOf(10.0 to 3.0))); update(p, 1200.0); update(p, 1100.0)
        assertTrue(p.hit); rearm(p, 1100.0); assertEquals(990.0, p.stop)
        assertFalse(p.targetHit) // ok
    }
    @Test fun nearWarningNotSpammed() {
        val p = Position.new("X", 1000.0, Rule(5.0))
        val n = listOf(958.0, 959.0, 957.0, 958.5, 956.0).sumOf { x -> update(p, x).count { it.kind == Kind.NEAR_STOP } }
        assertEquals(1, n)
    }
    @Test fun raiseNoteOnlyAfterOnePercent() {
        val p = Position.new("X", 1000.0, Rule(5.0))
        assertTrue(update(p, 1005.0).none { it.kind == Kind.STOP_RAISED })
        assertTrue(update(p, 1011.0).any { it.kind == Kind.STOP_RAISED })
    }
    @Test fun editAfterHitReArmsWhenPriceAboveNewStop() {
        val p = Position.new("X", 1000.0, Rule(5.0)); update(p, 940.0); assertTrue(p.hit)
        applyEdit(p, 1000.0, Rule(10.0), null); assertFalse(p.hit); assertEquals(900.0, p.stop)
    }

    // ---------- candle close ----------
    private fun ist(h: Int, m: Int, day: Int = 24) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, Market.IST).toEpochSecond()
    @Test fun candleCloseIgnoresRecoveredDip() {
        val c = CandleCloser(5)
        assertNull(c.add("X", ist(10, 0), 1000.0)); assertNull(c.add("X", ist(10, 2), 940.0)); assertNull(c.add("X", ist(10, 4), 990.0))
        assertEquals(990.0, c.add("X", ist(10, 5), 991.0))
    }
    @Test fun lastCandleOfDayJudgedAtClose() {
        val c = CandleCloser(5)
        c.add("X", ist(15, 25), 1000.0); assertNull(c.add("X", ist(15, 29), 900.0))
        assertNull(c.flush("X", ist(15, 29)))                 // candle still running
        assertEquals(900.0, c.flush("X", ist(15, 30)))        // judged at 3:30 PM
        assertNull(c.add("X", ist(9, 15, 28), 1000.0))         // not judged again next morning
        assertTrue(Market.justClosed(ist(15, 32))); assertFalse(Market.justClosed(ist(15, 40))); assertFalse(Market.justClosed(ist(15, 32, 25)))
    }

    // ---------- market ----------
    @Test fun marketHours() {
        assertFalse(Market.isOpen(ist(9, 14))); assertTrue(Market.isOpen(ist(9, 15))); assertTrue(Market.isOpen(ist(15, 30)))
        assertFalse(Market.isOpen(ist(15, 31))); assertFalse(Market.isOpen(ist(10, 0, 26))) // Saturday
    }
    @Test fun holidayClosed() {
        // 2026-12-25 Christmas is an NSE holiday; the phone app never passes a holiday list.
        assertFalse(Market.isOpen(ist(11, 0, 25)), "app treats NSE holidays as trading days")
    }

    // ---------- advisor ----------
    @Test fun autoBounds() {
        val calm = (0 until 60).map { Candle(100.5, 99.5, 100.0) }
        assertEquals(3.0, Advisor.suggest(calm).stopPct)
        val wild = (0 until 60).map { Candle(110.0, 90.0, 100.0) }
        assertEquals(15.0, Advisor.suggest(wild).stopPct)
        assertEquals(7.0, Advisor.suggest(emptyList()).stopPct)
        assertEquals(8.0, Advisor.suggest(calm.take(20)).stopPct)
    }

    // ---------- NSE IPO parsing ----------
    @Test fun priceBandWithThousandsComma() {
        val j = """{"data":[{"companyName":"Big Co","issuePrice":"Rs.1,050 to Rs.1,105","issueStartDate":"24-Dec-2026","issueEndDate":"26-Dec-2026","noOfTime":"2.5"}]}"""
        val i = Nse.parseIpos(j).single()
        println("band parsed as: ${i.band}")
        assertEquals("₹1050–1105", i.band)
    }
    @Test fun subscriptionWithX() {
        val j = """[{"companyName":"A","issuePrice":"100-105","noOfTime":"3.21x"}]"""
        assertEquals(3.21, Nse.parseIpos(j).single().overall)
    }
    @Test fun ipoDatesAndBand() {
        val j = """[{"companyName":"A Ltd","issuePrice":"Rs.100 to Rs.105","issueStartDate":"24-Dec-2026","issueEndDate":"26-Dec-2026","series":"SME","noOfTime":"1.5"}]"""
        val i = Nse.parseIpos(j).single()
        assertEquals("₹100–105", i.band); assertEquals("2026-12-24", i.openDate); assertTrue(i.sme); assertEquals(1.5, i.overall)
    }

    // ---------- IPO score ----------
    @Test fun scoreNeedsData() { assertNull(IpoScore.preListing(Ipo("A", gmp = 10.0)).score) }
    @Test fun scoreStrong() {
        val s = IpoScore.preListing(Ipo("A", qib = 80.0, gmp = 40.0, pe = 15.0, industryPe = 30.0, revenueGrowth = 40.0, profitGrowth = 40.0, freshShare = 1.0))
        assertEquals(100, s.score); assertEquals("Looks strong", s.verdict); assertEquals(0, s.risk)
    }
    @Test fun holdScoreUsesDailyCloses() {
        val calm = (0 until 30).map { Candle(101.0 + it, 99.0 + it, 100.0 + it) }
        val h = IpoScore.holdFromDaily(calm, 131.0, 100.0, 30)
        assertEquals("Holding up", h.verdict)
        val jumpy = (0 until 30).map { val c = if (it % 2 == 0) 100.0 else 112.0; Candle(c + 1, c - 1, c) }
        val j = IpoScore.holdFromDaily(jumpy, 100.0, 100.0, 30)
        assertTrue(j.parts.first { it.name == "Steadiness" }.points < 5, "daily swings of 12% should not look steady")
        assertNull(IpoScore.holdFromDaily(emptyList(), 100.0, 90.0, 0).score)
    }

    // ---------- fixes after build 6 ----------
    @Test fun gapThenFallOneSourceAcceptedOnSecondPrice() {
        val fl = f(); fl.check(q(1000.0))
        now += 20; assertNull(fl.check(q(930.0)))
        now += 20; assertEquals(916.0, fl.check(q(916.0)))
    }
    @Test fun twoBadTicksFarAwayNeedAgreement() {
        val fl = f(); fl.check(q(1000.0))
        now += 20; assertNull(fl.check(q(1.0, srcs[0])))
        now += 20; assertNull(fl.check(q(0.9, srcs[1])))       // 99% moves don't walk in
        now += 20; assertEquals(1003.0, fl.check(q(1003.0, srcs[2])))
    }
    @Test fun bounceBackAfterGapIsTaken() {
        val fl = f(); fl.check(q(1000.0))
        now += 20; assertNull(fl.check(q(920.0)))
        now += 20; assertEquals(1004.0, fl.check(q(1004.0)))   // the jump was a blip
    }
    @Test fun ipoTimelineSkipsHolidaysAndWeekend() {
        val i = Ipo("A", openDate = "2026-12-22", closeDate = "2026-12-24")
        val t = IpoTimeline.of(i)
        assertEquals(listOf("Opens", "Closes", "Allotment", "Shares in demat, refunds", "Listing"), t.map { it.name })
        assertEquals("2026-12-28", t[2].date); assertTrue(t[2].expected)   // 25 Dec holiday, 26-27 weekend
        assertEquals("2026-12-29", t[3].date); assertEquals("2026-12-30", t[4].date)
        val given = IpoTimeline.of(i.copy(listingDate = "2026-12-31")).last()
        assertEquals("2026-12-31", given.date); assertFalse(given.expected)
        assertEquals("2026-12-28", IpoTimeline.filled(i).allotmentDate)
        assertEquals(listOf("A allotment today"), IpoScore.dateAlerts(IpoTimeline.filled(i), "2026-12-28").map { it.first })
    }
    @Test fun recentlyListedParsed() {
        val j = """{"data":[{"symbol":"NEWCO","companyName":"New Co Ltd","issuePrice":"Rs.1,200","issueStartDate":"15-Dec-2026","issueEndDate":"17-Dec-2026","listingDate":"22-Dec-2026"}]}"""
        val i = Nse.parseIpos(j).single()
        assertEquals("2026-12-22", i.listingDate); assertEquals("₹1200", i.band); assertEquals("NEWCO", i.symbol)
        assertEquals(2L, IpoTimeline.daysListed(i, java.time.LocalDate.parse("2026-12-24")))
    }
    @Test fun plainErrors() {
        assertEquals("Price sites are limiting requests. Trying again shortly.", plainError("Yahoo Finance: HTTP 429"))
        assertEquals("No internet connection", plainError("java.net.UnknownHostException: query1.finance.yahoo.com"))
        assertNull(plainError(null))
        assertEquals("NSE turned the request away. Try Refresh in a minute.", plainSiteError("NSE", "NSE website: HTTP 403"))
    }
    @Test fun allotmentPagesAreHttps() {
        assertEquals(4, IpoTimeline.ALLOTMENT_PAGES.size)
        assertTrue(IpoTimeline.ALLOTMENT_PAGES.all { it.second.startsWith("https://") })
    }
    @Test fun alertTextsAreOneClearLine() {
        val p = Position.new("TCS", 1000.0, Rule(5.0, targetPct = 10.0))
        val up = update(p, 1100.0).first { it.kind == Kind.TARGET }
        assertEquals("TCS: up 10%", up.title); assertEquals("Now ₹1,100.00. Stop is ₹1,045.00", up.body)
        val hit = update(p, 1040.0).first { it.kind == Kind.STOP_HIT }
        assertEquals("TCS: stop hit", hit.title); assertEquals("Now ₹1,040.00, below your stop ₹1,045.00", hit.body)
    }
    // Trimmed copy of Groww's real reply, saved by the phone check on 24 Dec 2026.
    private val growwSample = """{"ipoCompanyListingOrderMap": {"UPCOMING": [{"additionalTxt": "Bid starts on 28 Dec at 10 AM", "isSme": false, "searchId": "transline-technologies-ipo", "symbol": "TRANSLINE", "growwShortName": "Transline Technologies", "biddingStartDate": "2026-12-28", "dailyStartTime": "10:00:00", "listingDate": "2027-01-04", "minPrice": 252.0, "maxPrice": 265.0}], "LISTED": [{"additionalTxt": "Listed at 114.0 for 5.00% loss", "isSme": true, "searchId": "harit-industries-ipo", "symbol": "HARITIND", "growwShortName": "Harit Industries", "biddingStartDate": "2026-12-17", "dailyStartTime": "10:00:00", "listingDate": "2026-12-24", "minPrice": 114.0, "maxPrice": 120.0, "issuePrice": 120, "listingGains": -5.0, "listingPrice": 114.0}], "CLOSED": [{"additionalTxt": "Listing on 31 Dec at 10 AM", "isSme": false, "searchId": "ndr-invit-trust-ipo", "symbol": "NDRINVIT", "growwShortName": "NDR INVIT Trust", "biddingStartDate": "2026-12-18", "dailyStartTime": "10:00:00", "listingDate": "2026-12-31", "minPrice": 144.0, "maxPrice": 145.0}], "ACTIVE": [{"additionalTxt": "IPO closes today at 4:50 PM", "isSme": false, "searchId": "supreet-chemicals-ipo", "symbol": "SUPREET", "growwShortName": "Supreet Chemicals", "biddingStartDate": "2026-12-22", "biddingEndDate": "2026-12-24", "lastBidPlaceTime": "16:50:00", "allotmentDate": "2026-12-28", "totalSubscriptionRate": 5.06, "minPrice": 134.0, "maxPrice": 142.0, "preApplyOpen": false, "isin": "INE0LDS01021", "lotSize": 105, "minBidQuantity": 105, "tickSize": 1.0}]}}"""
    @Test fun growwListParsed() {
        val g = Groww.parse(growwSample)
        val active = g.open.first { it.symbol == "SUPREET" }
        assertEquals("₹134–142", active.band); assertEquals(105, active.lot); assertEquals(5.06, active.overall)
        assertEquals("2026-12-24", active.closeDate); assertEquals("2026-12-28", active.allotmentDate)
        val up = g.open.first { it.symbol == "TRANSLINE" }; assertEquals("2026-12-28", up.openDate); assertEquals("2027-01-04", up.listingDate)
        val listed = g.listed.single(); assertEquals(120.0, listed.issuePrice); assertEquals(114.0, listed.listingPrice); assertEquals(-5.0, listed.listingGain); assertTrue(listed.sme)
        assertEquals(Groww.NAME, listed.source)
    }
    @Test fun feedFallsBackToGrowwWhenNseBlocks() {
        val blocked = Result.failure<List<Ipo>>(RateLimited("NSE website: HTTP 403"))
        val f = IpoFeed.load(java.time.LocalDate.parse("2026-12-24"), { Triple(blocked, blocked, blocked) }, { Result.success(Groww.parse(growwSample)) })
        assertEquals(Groww.NAME, f.source); assertNull(f.error)
        assertTrue(f.open.any { it.symbol == "SUPREET" }); assertTrue(f.open.any { it.symbol == "NDRINVIT" })   // closed, lists 31 Dec
        assertEquals(listOf("HARITIND"), f.recent.map { it.symbol })
        val none = IpoFeed.load(java.time.LocalDate.parse("2026-12-24"), { Triple(blocked, blocked, blocked) }, { Result.failure(RateLimited("x 429")) })
        assertNull(none.source); assertEquals("NSE turned the request away. Try Refresh in a minute.", none.error)
    }
    @Test fun feedPrefersNse() {
        val nse = Result.success(listOf(Ipo("Official Co", closeDate = "2026-12-26")))
        var askedGroww = false
        val f = IpoFeed.load(java.time.LocalDate.parse("2026-12-24"), { Triple(nse, nse, nse) }, { askedGroww = true; Result.failure(Exception()) })
        assertEquals("NSE", f.source); assertFalse(askedGroww); assertEquals("2026-12-28", f.open.single().allotmentDate)
    }
    // ---------- smart checking ----------
    @Test fun smartCheckingSlowFarFastNear() {
        val open = ist(11, 0)
        assertEquals(Schedule.Decision(false, open + 300), Schedule.decide(open, listOf(6.0, 4.0)))
        assertEquals(Schedule.Decision(true, null), Schedule.decide(open, listOf(6.0, 1.5)))
        assertEquals(Schedule.Decision(false, open + 300), Schedule.decide(open, listOf(null)))     // no price yet: normal pace
        assertEquals(Schedule.Decision(false, null), Schedule.decide(open, emptyList()))           // nothing to watch
    }
    @Test fun smartCheckingSleepsOutsideMarketHours() {
        assertEquals(ist(9, 15), Schedule.decide(ist(7, 0), listOf(1.0)).nextAt)                  // before open
        assertEquals(Schedule.Decision(true, null), Schedule.decide(ist(15, 33), listOf(1.0)))     // last candle look
        assertEquals(ist(9, 15, 28), Schedule.decide(ist(16, 0), listOf(1.0)).nextAt)              // 25 Dec holiday, weekend
        assertEquals(ist(9, 15, 28), Schedule.decide(ist(10, 0, 25), listOf(1.0)).nextAt)          // on the holiday itself
    }
    @Test fun dailyWakeTimes() {
        assertEquals(ist(15, 35), Schedule.nextAt(ist(12, 0), 15, 35, tradingOnly = true))
        assertEquals(ist(15, 35, 28), Schedule.nextAt(ist(16, 0), 15, 35, tradingOnly = true))
        assertEquals(ist(9, 0, 25), Schedule.nextAt(ist(16, 0), 9, 0, tradingOnly = false))
    }
}
