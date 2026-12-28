package com.stoploss.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

fun httpGet(url: String, headers: Map<String, String> = emptyMap(), name: String): String {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "en-IN,en;q=0.9")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val code = c.responseCode
        if (code == 403 || code == 429) throw RateLimited("$name: HTTP $code")
        if (code !in 200..299) throw SourceError("$name: HTTP $code")
        return c.inputStream.bufferedReader().readText()
    } catch (e: SourceError) { throw e } catch (e: Exception) { throw SourceError("$name: ${e.message}") } finally { c.disconnect() }
}

private fun num(text: String, key: String): Double? =
    Regex("\"$key\"\\s*:\\s*(-?[0-9.]+(?:[eE][-+]?[0-9]+)?)").find(text)?.groupValues?.get(1)?.toDoubleOrNull()

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

object Yahoo : Source {
    override val name = "Yahoo Finance"
    fun ticker(s: String, ex: String) = s + if (ex == "BSE") ".BO" else ".NS"
    fun parse(symbol: String, json: String): Quote {
        val price = num(json, "regularMarketPrice") ?: throw SourceError("Yahoo: no price for $symbol")
        val ts = num(json, "regularMarketTime") ?: throw SourceError("Yahoo: no time for $symbol")
        return Quote(symbol, price, ts.toLong(), name, num(json, "chartPreviousClose") ?: num(json, "previousClose"))
    }
    private var host = "query1"
    private fun get(path: String): String = try {
        httpGet("https://$host.finance.yahoo.com$path", name = name)
    } catch (e: SourceError) {
        host = if (host == "query1") "query2" else "query1" // the other Yahoo host often answers when one refuses
        httpGet("https://$host.finance.yahoo.com$path", name = name)
    }
    override fun fetch(symbol: String, exchange: String) =
        parse(symbol, get("/v8/finance/chart/${enc(ticker(symbol, exchange))}?interval=1m&range=1d"))

    data class Hit(val symbol: String, val exchange: String, val name: String)

    /** Company name search, Indian listings only. */
    fun parseSearch(json: String): List<Hit> {
        val arr = JSONObject(json).optJSONArray("quotes") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val q = arr.optJSONObject(i) ?: return@mapNotNull null
            val sym = q.optString("symbol")
            val ex = when {
                sym.endsWith(".NS") -> "NSE"
                sym.endsWith(".BO") -> "BSE"
                else -> return@mapNotNull null
            }
            val type = q.optString("quoteType")
            if (type.isNotEmpty() && type != "EQUITY") return@mapNotNull null
            val nm = q.optString("longname").ifBlank { q.optString("shortname") }.ifBlank { sym }
            Hit(sym.substringBeforeLast('.'), ex, nm)
        }.distinctBy { it.symbol + it.exchange }
    }
    fun search(text: String): List<Hit> =
        parseSearch(get("/v1/finance/search?q=${enc(text)}&quotesCount=15&newsCount=0&listsCount=0"))

    fun parseDaily(json: String): List<Candle> {
        fun arr(k: String) = Regex("\"$k\"\\s*:\\s*\\[([^\\]]*)]").find(json)?.groupValues?.get(1)
            ?.split(",")?.map { it.trim().toDoubleOrNull() } ?: emptyList()
        val h = arr("high"); val l = arr("low"); val c = arr("close")
        return h.indices.mapNotNull { i ->
            val a = h.getOrNull(i); val b = l.getOrNull(i); val d = c.getOrNull(i)
            if (a != null && b != null && d != null) Candle(a, b, d) else null
        }
    }
    fun daily(symbol: String, exchange: String): List<Candle> =
        parseDaily(httpGet("https://query1.finance.yahoo.com/v8/finance/chart/${enc(ticker(symbol, exchange))}?interval=1d&range=3mo", name = name))
}

/** Official prices, but the site needs cookies and may block; used as a backup, NSE symbols only. */
object Nse : Source {
    override val name = "NSE website"
    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ALL)
    private var warm = 0L
    private val FMT = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss", Locale.ENGLISH)
    fun parse(symbol: String, json: String): Quote {
        val price = num(json, "lastPrice") ?: throw SourceError("NSE: no price for $symbol")
        val stamp = Regex("\"lastUpdateTime\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1) ?: throw SourceError("NSE: no time")
        val ts = LocalDateTime.parse(stamp, FMT).atZone(Market.IST).toEpochSecond()
        return Quote(symbol, price, ts, name)
    }
    fun api(path: String): String {
        java.net.CookieHandler.setDefault(cookies)
        val now = System.currentTimeMillis()
        if (now - warm > 600_000) { httpGet("https://www.nseindia.com/", mapOf("Accept" to "text/html"), name); warm = now }
        return httpGet("https://www.nseindia.com$path", mapOf("Accept" to "application/json", "Referer" to "https://www.nseindia.com/"), name)
    }
    override fun fetch(symbol: String, exchange: String): Quote {
        if (exchange != "NSE") throw SourceError("NSE: BSE symbols not covered")
        return parse(symbol, api("/api/quote-equity?symbol=${enc(symbol)}"))
    }

    private val DAY = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH)
    private fun date(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() }?.let {
        runCatching { java.time.LocalDate.parse(it.split(" ")[0], DAY).toString() }.getOrNull()
    }
    private fun JSONObject.str(vararg keys: String): String? = keys.firstNotNullOfOrNull { k -> optString(k).trim().takeIf { it.isNotEmpty() && it != "null" && it != "-" } }

    /** Open and upcoming IPOs from NSE's own IPO pages. Field names vary, so several are tried. */
    fun parseIpos(json: String): List<Ipo> {
        val t = json.trim()
        val arr = if (t.startsWith("[")) JSONArray(t) else JSONObject(t).let { o -> o.optJSONArray("data") ?: o.optJSONArray("ipoData") ?: JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.str("companyName", "company", "name") ?: return@mapNotNull null
            val bandText = (o.str("issuePrice", "priceBand", "price") ?: "").replace(Regex("(?<=\\d),(?=\\d)"), "")
            val nums = Regex("[0-9]+(?:\\.[0-9]+)?").findAll(bandText).map { it.value }.toList()
            val band = when (nums.size) { 0 -> null; 1 -> "₹${nums[0]}"; else -> "₹${nums[0]}–${nums[1]}" }
            val series = (o.str("series", "issueType", "category") ?: "").uppercase()
            Ipo(name = name, band = band, lot = o.str("lotSize", "marketLot", "bidLot")?.filter { it.isDigit() }?.toIntOrNull(),
                openDate = date(o.str("issueStartDate", "startDate", "openDate")), closeDate = date(o.str("issueEndDate", "endDate", "closeDate")),
                listingDate = date(o.str("listingDate", "listing_date", "dateOfListing")),
                overall = o.str("noOfTime", "subscription", "timesSubscribed")?.let { Regex("[0-9]+(?:\\.[0-9]+)?").find(it.replace(",", ""))?.value?.toDoubleOrNull()?.let(::r2) },
                sme = "SME" in series || o.optBoolean("isSme"), symbol = o.str("symbol"))
        }
    }
    fun currentIpos(): List<Ipo> = parseIpos(api("/api/ipo-current-issue"))
    fun upcomingIpos(): List<Ipo> = parseIpos(api("/api/all-upcoming-issues?category=ipo"))
    /** Issues that have already closed, including ones that listed recently. */
    fun pastIpos(): List<Ipo> = parseIpos(api("/api/public-past-issues"))
}

object GoogleFinance : Source {
    override val name = "Google Finance"
    fun parse(symbol: String, html: String): Quote {
        val price = Regex("data-last-price=\"([0-9.]+)\"").find(html)?.groupValues?.get(1)?.toDoubleOrNull()
            ?: throw SourceError("Google: no price for $symbol")
        val ts = Regex("data-last-normal-market-timestamp=\"([0-9]+)\"").find(html)?.groupValues?.get(1)?.toLongOrNull()
            ?: throw SourceError("Google: no time for $symbol")
        return Quote(symbol, price, ts, name)
    }
    override fun fetch(symbol: String, exchange: String) =
        parse(symbol, httpGet("https://www.google.com/finance/quote/${enc(symbol)}:${if (exchange == "BSE") "BOM" else "NSE"}?hl=en", name = name))
}

/** Groww's public IPO list (unofficial). Used when NSE turns the app away; it also gives listing gains and allotment dates. */
object Groww {
    const val NAME = "Groww (unofficial)"
    data class Lists(val open: List<Ipo>, val closed: List<Ipo>, val listed: List<Ipo>)

    fun parse(json: String): Lists {
        val m = JSONObject(json).optJSONObject("ipoCompanyListingOrderMap") ?: JSONObject()
        fun list(key: String) = m.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::ipo) } } ?: emptyList()
        return Lists(list("ACTIVE") + list("UPCOMING"), list("CLOSED"), list("LISTED"))
    }

    private fun ipo(o: JSONObject): Ipo? {
        val name = o.optString("growwShortName").ifBlank { o.optString("companyName") }.ifBlank { return null }
        fun d(k: String) = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() } else null
        fun s(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }
        val lo = d("minPrice"); val hi = d("maxPrice")
        val band = when { hi == null -> null; lo == null || lo == hi -> "₹${fmt(hi)}"; else -> "₹${fmt(lo)}–${fmt(hi)}" }
        val lot = o.optInt("lotSize", 0).takeIf { it > 0 }
            ?: o.optJSONArray("categories")?.optJSONObject(0)?.optInt("lotSize", 0)?.takeIf { it > 0 }
        return Ipo(name = name, band = band, lot = lot, openDate = s("biddingStartDate"), closeDate = s("biddingEndDate"),
            allotmentDate = s("allotmentDate"), listingDate = s("listingDate"), overall = d("totalSubscriptionRate")?.let(::r2),
            sme = o.optBoolean("isSme"), symbol = s("symbol"), issuePrice = d("issuePrice"), listingPrice = d("listingPrice"),
            listingGain = d("listingGains"), source = NAME)
    }

    fun all(): Lists = parse(httpGet("https://groww.in/v1/api/stocks_primary_market_data/v2/ipo/all", mapOf("Accept" to "application/json"), NAME))
}

/** Open, upcoming and recently listed IPOs: NSE first, Groww when NSE doesn't answer. */
object IpoFeed {
    data class Feed(val open: List<Ipo>, val recent: List<Ipo>, val source: String?, val error: String?, val partial: Boolean)

    fun load(today: java.time.LocalDate, nse: () -> Triple<Result<List<Ipo>>, Result<List<Ipo>>, Result<List<Ipo>>> = {
        Triple(runCatching { Nse.currentIpos() }, runCatching { Nse.upcomingIpos() }, runCatching { Nse.pastIpos() })
    }, groww: () -> Result<Groww.Lists> = { runCatching { Groww.all() } }): Feed {
        val (now, soon, past) = nse()
        val nseOk = now.isSuccess || soon.isSuccess
        val g = if (!nseOk || past.isFailure) groww() else null
        fun recent(l: List<Ipo>) = l.filter { (IpoTimeline.daysListed(it, today) ?: 99) <= 30 }.sortedByDescending { it.listingDate }.distinctBy { it.name }.take(15)
        val gl = g?.getOrNull()
        val open: List<Ipo>; val source: String?
        if (nseOk) { open = now.getOrDefault(emptyList()) + soon.getOrDefault(emptyList()); source = "NSE" }
        else if (gl != null) { open = gl.open + gl.closed.filter { (it.listingDate ?: "9999") >= today.toString() }; source = Groww.NAME }
        else { open = emptyList(); source = null }
        val rec = recent(past.getOrNull() ?: gl?.listed ?: emptyList())
        val err = if (source == null) (now.exceptionOrNull() ?: g?.exceptionOrNull())?.let { plainSiteError("NSE", it.message ?: it.javaClass.simpleName) } else null
        return Feed(open.distinctBy { it.name }.map { IpoTimeline.filled(it) }, rec, source, err, nseOk && (now.isFailure || soon.isFailure))
    }
}
