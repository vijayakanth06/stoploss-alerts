package com.stoploss.app

import android.content.Context
import com.stoploss.core.Ipo
import com.stoploss.core.Kind
import com.stoploss.core.Mode
import com.stoploss.core.Position
import com.stoploss.core.Rule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Item(
    val id: Long,
    val symbol: String,
    val exchange: String,
    val name: String,
    val auto: Boolean,
    val ipoIssue: Double?,
    val listedOn: String?,
    val pos: Position,
    val live: Double? = null,
    val at: Long? = null,
    val source: String? = null,
    val prevClose: Double? = null,
    val history: List<Triple<Long, Double, Double>> = emptyList(), // time, price, stop
)

data class Alert(val id: Long, val ts: Long, val kind: Kind, val title: String, val body: String)

data class SourceState(val name: String, val ok: Boolean, val next: Boolean)

data class State(
    val items: List<Item> = emptyList(),
    val ipos: List<Pair<Long, Ipo>> = emptyList(),
    val alerts: List<Alert> = emptyList(),
    val sources: List<SourceState> = emptyList(),
    val lastCheck: Long? = null,
    val log: List<String> = emptyList(),
    val problem: String? = null,
    val update: Pair<Int, String>? = null, // newer build number and its download address
)

/** Everything the app keeps, saved as one JSON file. */
object Store {
    private lateinit var file: File
    private val lock = Any()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var nextId = 1L
    val kv = mutableMapOf<String, String>()
    private val trash = mutableMapOf<Long, Item>()

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "stoploss.json")
        if (file.exists()) runCatching { load(JSONObject(file.readText())) }
    }

    fun <T> edit(block: (State) -> Pair<State, T>): T = synchronized(lock) {
        val (s, r) = block(_state.value)
        _state.value = s
        save()
        r
    }

    fun newId(): Long = synchronized(lock) { nextId++ }

    fun put(item: Item) = edit { s ->
        val list = s.items.toMutableList()
        val i = list.indexOfFirst { it.id == item.id }
        if (i >= 0) list[i] = item else list += item
        s.copy(items = list) to Unit
    }

    fun item(id: Long) = state.value.items.firstOrNull { it.id == id }

    fun remove(id: Long) = edit { s ->
        s.items.firstOrNull { it.id == id }?.let { trash[id] = it }
        s.copy(items = s.items.filter { it.id != id }) to Unit
    }

    fun restore(id: Long) {
        val it = synchronized(lock) { trash.remove(id) } ?: return
        put(it)
    }

    fun putIpo(id: Long, ipo: Ipo) = edit { s ->
        val list = s.ipos.toMutableList()
        val i = list.indexOfFirst { it.first == id }
        if (i >= 0) list[i] = id to ipo else list += id to ipo
        s.copy(ipos = list) to Unit
    }

    fun removeIpo(id: Long) = edit { s -> s.copy(ipos = s.ipos.filter { it.first != id }) to Unit }

    fun addAlert(kind: Kind, title: String, body: String, ts: Long): Long = edit { s ->
        val a = Alert(nextId++, ts, kind, title, body)
        s.copy(alerts = (listOf(a) + s.alerts).take(50)) to a.id
    }

    fun setStatus(sources: List<SourceState>, lastCheck: Long?, log: List<String>, problem: String?) = synchronized(lock) {
        _state.value = _state.value.copy(sources = sources, lastCheck = if (problem == null) lastCheck else _state.value.lastCheck,
            log = (log + _state.value.log).take(8), problem = problem)
    }

    fun setUpdate(u: Pair<Int, String>?) = synchronized(lock) { _state.value = _state.value.copy(update = u) }

    fun setKv(k: String, v: String) = synchronized(lock) { kv[k] = v; save() }

    // ---------- JSON ----------
    private fun save() {
        val s = _state.value
        val o = JSONObject()
        o.put("nextId", nextId)
        o.put("items", JSONArray(s.items.map { itemJson(it) }))
        o.put("ipos", JSONArray(s.ipos.map { (id, i) -> ipoJson(i).put("id", id) }))
        o.put("alerts", JSONArray(s.alerts.map { JSONObject().put("id", it.id).put("ts", it.ts).put("kind", it.kind.name).put("title", it.title).put("body", it.body) }))
        o.put("kv", JSONObject(kv as Map<*, *>))
        val tmp = File(file.parentFile, "stoploss.json.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }

    private fun load(o: JSONObject) {
        nextId = o.optLong("nextId", 1)
        val items = o.optJSONArray("items")?.let { a -> (0 until a.length()).mapNotNull { runCatching { itemFrom(a.getJSONObject(it)) }.getOrNull() } } ?: emptyList()
        val ipos = o.optJSONArray("ipos")?.let { a -> (0 until a.length()).map { val j = a.getJSONObject(it); j.getLong("id") to ipoFrom(j) } } ?: emptyList()
        val alerts = o.optJSONArray("alerts")?.let { a -> (0 until a.length()).map { val j = a.getJSONObject(it)
            Alert(j.getLong("id"), j.getLong("ts"), Kind.valueOf(j.getString("kind")), j.getString("title"), j.getString("body")) } } ?: emptyList()
        o.optJSONObject("kv")?.let { k -> k.keys().forEach { kv[it] = k.getString(it) } }
        _state.value = State(items, ipos, alerts)
    }

    private fun JSONObject.optD(k: String): Double? = if (has(k) && !isNull(k)) getDouble(k) else null
    private fun JSONObject.optS(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null

    private fun ruleJson(r: Rule) = JSONObject().put("stopPct", r.stopPct).put("mode", r.mode.name)
        .put("targetPct", r.targetPct ?: JSONObject.NULL).put("breakevenPct", r.breakevenPct ?: JSONObject.NULL)
        .put("tiers", JSONArray(r.tiers.map { JSONArray(listOf(it.first, it.second)) })).put("closeOnly", r.closeOnly)

    private fun ruleFrom(j: JSONObject): Rule {
        val t = j.optJSONArray("tiers")
        return Rule(j.getDouble("stopPct"), Mode.valueOf(j.getString("mode")), j.optD("targetPct")?.takeIf { it > 0 }, j.optD("breakevenPct")?.takeIf { it > 0 },
            if (t == null) emptyList() else (0 until t.length()).map { t.getJSONArray(it).let { p -> p.getDouble(0) to p.getDouble(1) } },
            closeOnly = j.optBoolean("closeOnly"))
    }

    private fun itemJson(i: Item): JSONObject {
        val p = i.pos
        return JSONObject().put("id", i.id).put("symbol", i.symbol).put("exchange", i.exchange).put("name", i.name).put("auto", i.auto)
            .put("ipoIssue", i.ipoIssue ?: JSONObject.NULL).put("listedOn", i.listedOn ?: JSONObject.NULL)
            .put("live", i.live ?: JSONObject.NULL).put("prevClose", i.prevClose ?: JSONObject.NULL).put("at", i.at ?: JSONObject.NULL).put("source", i.source ?: JSONObject.NULL)
            .put("history", JSONArray(i.history.takeLast(400).map { JSONArray(listOf(it.first, it.second, it.third)) }))
            .put("pos", JSONObject().put("buy", p.buy).put("qty", p.qty ?: JSONObject.NULL).put("high", p.high).put("stop", p.stop)
                .put("hit", p.hit).put("warned", p.warned).put("targetHit", p.targetHit).put("notedStop", p.notedStop).put("notedHigh", p.notedHigh)
                .put("lastPrice", p.lastPrice ?: JSONObject.NULL).put("rule", ruleJson(p.rule)))
    }

    private fun itemFrom(j: JSONObject): Item {
        val pj = j.getJSONObject("pos")
        val sym = j.getString("symbol")
        val pos = Position(sym, pj.getDouble("buy"), ruleFrom(pj.getJSONObject("rule")), pj.optD("qty"), pj.getDouble("high"), pj.getDouble("stop"),
            pj.optBoolean("hit"), pj.optBoolean("warned"), pj.optBoolean("targetHit"), pj.optDouble("notedStop", 0.0), pj.optD("lastPrice"),
            notedHigh = pj.optDouble("notedHigh", pj.getDouble("high"))) // stocks saved before this build start from their current peak, so no old highs are told
        val h = j.optJSONArray("history")
        return Item(j.getLong("id"), sym, j.getString("exchange"), j.getString("name"), j.optBoolean("auto"), j.optD("ipoIssue"), j.optS("listedOn"),
            pos, j.optD("live"), if (!j.has("at") || j.isNull("at")) null else j.optLong("at"), j.optS("source"), j.optD("prevClose"),
            if (h == null) emptyList() else (0 until h.length()).map { h.getJSONArray(it).let { a -> Triple(a.getLong(0), a.getDouble(1), a.getDouble(2)) } })
    }

    fun ipoJson(i: Ipo): JSONObject = JSONObject().put("name", i.name).put("band", i.band ?: JSONObject.NULL).put("lot", i.lot ?: JSONObject.NULL)
        .put("openDate", i.openDate ?: JSONObject.NULL).put("closeDate", i.closeDate ?: JSONObject.NULL)
        .put("allotmentDate", i.allotmentDate ?: JSONObject.NULL).put("listingDate", i.listingDate ?: JSONObject.NULL)
        .put("qib", i.qib ?: JSONObject.NULL).put("nii", i.nii ?: JSONObject.NULL).put("retail", i.retail ?: JSONObject.NULL)
        .put("overall", i.overall ?: JSONObject.NULL).put("gmp", i.gmp ?: JSONObject.NULL).put("pe", i.pe ?: JSONObject.NULL)
        .put("industryPe", i.industryPe ?: JSONObject.NULL).put("revenueGrowth", i.revenueGrowth ?: JSONObject.NULL)
        .put("profitGrowth", i.profitGrowth ?: JSONObject.NULL).put("freshShare", i.freshShare ?: JSONObject.NULL).put("sme", i.sme)

    fun ipoFrom(j: JSONObject) = Ipo(j.getString("name"), j.optS("band"), if (j.isNull("lot") || !j.has("lot")) null else j.getInt("lot"),
        j.optS("openDate"), j.optS("closeDate"), j.optS("allotmentDate"), j.optS("listingDate"),
        j.optD("qib"), j.optD("nii"), j.optD("retail"), j.optD("overall"), j.optD("gmp"), j.optD("pe"), j.optD("industryPe"),
        j.optD("revenueGrowth"), j.optD("profitGrowth"), j.optD("freshShare"), j.optBoolean("sme"))
}
