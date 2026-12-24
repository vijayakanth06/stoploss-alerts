package com.stoploss.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import kotlin.test.Test

/**
 * Asks the real price and IPO sites, using the app's own code. Runs only with LIVE=1 (the phone-check workflow),
 * never in the normal build. Writes what each site returned to build/live.txt and does not fail on a site error.
 */
class LiveCheck {
    @Test fun sites() {
        assumeTrue(System.getenv("LIVE") == "1")
        val out = StringBuilder()
        fun step(name: String, f: () -> String) {
            val r = runCatching(f)
            out.append(if (r.isSuccess) "OK    $name: ${r.getOrThrow()}\n" else "FAIL  $name: ${r.exceptionOrNull()?.let { it.javaClass.simpleName + " " + it.message }}\n")
        }
        val now = System.currentTimeMillis() / 1000
        fun q(x: Quote) = "₹${x.price} at ${Market.now(x.ts).toLocalTime()} IST (${(now - x.ts) / 60} min old), prev close ${x.prevClose}"
        step("Yahoo price RELIANCE NSE") { q(Yahoo.fetch("RELIANCE", "NSE")) }
        step("Yahoo price TCS BSE") { q(Yahoo.fetch("TCS", "BSE")) }
        step("Yahoo search 'tata motors'") { Yahoo.search("tata motors").take(4).joinToString { "${it.symbol} ${it.exchange} ${it.name}" } }
        step("Yahoo search 'hdfc'") { Yahoo.search("hdfc").take(4).joinToString { "${it.symbol} ${it.exchange} ${it.name}" } }
        step("Yahoo daily RELIANCE") { Yahoo.daily("RELIANCE", "NSE").let { "${it.size} days, last close ${it.lastOrNull()?.close}, auto stop ${Advisor.suggest(it).stopPct}%" } }
        step("NSE price RELIANCE") { q(Nse.fetch("RELIANCE", "NSE")) }
        step("NSE current IPOs") { Nse.currentIpos().let { l -> "${l.size}: " + l.take(5).joinToString { "${it.name} ${it.band} ${it.openDate}..${it.closeDate} ${it.overall}x" } } }
        step("NSE upcoming IPOs") { Nse.upcomingIpos().let { l -> "${l.size}: " + l.take(5).joinToString { "${it.name} ${it.band} ${it.openDate}" } } }
        step("NSE past IPOs") { Nse.pastIpos().let { l -> "${l.size}: " + l.take(5).joinToString { "${it.name} ${it.symbol} listed ${it.listingDate}" } } }
        step("Google price RELIANCE") { q(GoogleFinance.fetch("RELIANCE", "NSE")) }
        println(out)
        File("build").mkdirs(); File("build/live.txt").writeText(out.toString())
    }
}
