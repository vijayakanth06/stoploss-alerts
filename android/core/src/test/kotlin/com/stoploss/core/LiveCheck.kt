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
        // Raw looks at other possible sources (status and the first part of the reply), to pick fallbacks.
        fun probe(name: String, url: String, find: String? = null) = step("probe $name") {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept-Language", "en-IN,en;q=0.9")
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            val at = find?.let { body.indexOf(it) } ?: -1
            "HTTP $code, ${body.length} chars: " + (if (at >= 0) body.substring(at, minOf(body.length, at + 300)) else body.take(300)).replace("\n", " ")
        }
        probe("Groww IPO list", "https://groww.in/v1/api/stocks_primary_market_data/v2/ipo/all")
        step("save Groww sample") {
            val c = java.net.URL("https://groww.in/v1/api/stocks_primary_market_data/v2/ipo/all").openConnection() as java.net.HttpURLConnection
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            val b = c.inputStream.bufferedReader().readText(); File("build").mkdirs(); File("build/groww.json").writeText(b); "${b.length} chars saved"
        }
        probe("BSE IPO list", "https://api.bseindia.com/BseIndiaAPI/api/IPOIssues/w")
        probe("Google page", "https://www.google.com/finance/quote/RELIANCE:NSE?hl=en", "data-last-price")
        probe("Google page start", "https://www.google.com/finance/quote/RELIANCE:NSE?hl=en", "YMlKec")
        probe("Yahoo chart raw", "https://query1.finance.yahoo.com/v8/finance/chart/RELIANCE.NS?range=1d&interval=1m")
        probe("NSE home", "https://www.nseindia.com/")
        println(out)
        File("build").mkdirs(); File("build/live.txt").writeText(out.toString())
    }
}
