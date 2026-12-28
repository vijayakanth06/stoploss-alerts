package com.stoploss.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.repeatOnLifecycle
import com.stoploss.core.IpoTimeline
import com.stoploss.core.holdFromDaily
import com.stoploss.core.plainError
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stoploss.core.Insight
import com.stoploss.core.IpoScore
import com.stoploss.core.Kind
import com.stoploss.core.Market
import com.stoploss.core.Mode
import com.stoploss.core.currentGap
import com.stoploss.core.fmt
import com.stoploss.core.inr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

sealed interface Screen {
    data object Home : Screen
    data class Stock(val id: Long) : Screen
    data class IpoView(val id: Long) : Screen
    data class LiveIpo(val ipo: com.stoploss.core.Ipo) : Screen
}

sealed interface Sheet {
    data class EditStock(val id: Long?, val from: com.stoploss.core.Ipo? = null) : Sheet
    data class EditIpo(val id: Long?) : Sheet
}

fun rupees(x: Double?) = if (x == null) "—" else inr(x).substringBefore(".")
fun pct(x: Double?) = if (x == null) "—" else (if (x >= 0) "+" else "−") + "%.2f".format(abs(x)) + "%"
private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
fun clock(ts: Long) = Market.now(ts).format(TIME)
fun today() = Market.now(System.currentTimeMillis() / 1000).toLocalDate().toString()

class LiveIpos(
    val list: List<com.stoploss.core.Ipo>? = null, val error: String? = null, val loading: Boolean = false, val at: Long? = null,
    val recent: List<com.stoploss.core.Ipo> = emptyList(), val partial: Boolean = false, val source: String? = null,
)

@Composable
fun AppUi(act: MainActivity) {
    StopTheme {
        val st by Store.state.collectAsState()
        var screen by remember { mutableStateOf<Screen>(Screen.Home) }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var sheet by remember { mutableStateOf<Sheet?>(null) }
        var live by remember { mutableStateOf(LiveIpos()) }
        var updating by remember { mutableStateOf<Float?>(null) }
        var refreshing by remember { mutableStateOf(false) }
        val snack = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

        // Only while the app is on screen: prices refresh every 30 seconds. Nothing runs from here once you leave the app.
        LaunchedEffect(Unit) {
            act.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    withContext(Dispatchers.IO) { runCatching { Checker.check(act, minGap = 25) }; Watcher.plan(act) }
                    delay(30_000)
                }
            }
        }
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Updater.check(act) } }

        fun loadIpos() {
            live = LiveIpos(live.list, null, true, live.at, live.recent, false, live.source)
            scope.launch {
                val r = withContext(Dispatchers.IO) {
                    val f = com.stoploss.core.IpoFeed.load(java.time.LocalDate.parse(today()))
                    if (f.source == null) LiveIpos(live.list, f.error, false, live.at, f.recent.ifEmpty { live.recent }, false, live.source)
                    else LiveIpos(f.open, null, false, System.currentTimeMillis() / 1000, f.recent.ifEmpty { live.recent }, f.partial, f.source)
                }
                live = r
            }
        }
        LaunchedEffect(tab) { if (tab == 1 && live.list == null && !live.loading) loadIpos() }

        fun refreshStocks() {
            if (refreshing) return
            refreshing = true
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { Checker.check(act, minGap = 0) }; Watcher.plan(act) }
                refreshing = false
            }
        }
        fun removeStock(id: Long) {
            val sym = Store.item(id)?.symbol ?: return
            Store.remove(id); screen = Screen.Home
            scope.launch { if (snack.showSnackbar("Removed $sym", "Undo") == SnackbarResult.ActionPerformed) Store.restore(id) }
        }
        fun removeIpo(id: Long) {
            val ipo = st.ipos.firstOrNull { it.first == id } ?: return
            Store.removeIpo(id); screen = Screen.Home
            scope.launch { if (snack.showSnackbar("Removed ${ipo.second.name}", "Undo") == SnackbarResult.ActionPerformed) Store.putIpo(id, ipo.second) }
        }
        fun update() {
            val u = st.update ?: return
            if (!Updater.canInstall(act)) { Updater.allowInstalls(act); return }
            updating = 0f
            scope.launch {
                val err = withContext(Dispatchers.IO) {
                    runCatching { Updater.downloadAndInstall(act, u.second) { f -> updating = f } }.exceptionOrNull()
                }
                updating = null
                if (err != null) snack.showSnackbar("Update failed. Try again.")
            }
        }
        fun checkUpdate() {
            scope.launch {
                val err = withContext(Dispatchers.IO) { Updater.check(act) }
                snack.showSnackbar(err ?: if (Store.state.value.update != null) "Update available" else "You're on the latest version")
            }
        }

        Scaffold(snackbarHost = { SnackbarHost(snack) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
            Box(Modifier.fillMaxSize().padding(pad)) {
                when (val s = screen) {
                    Screen.Home -> Home(st, tab, { tab = it }, act.batteryOk.value, act::askBattery, act.notifyOk.value, act::askNotifications, live, ::loadIpos, refreshing, ::refreshStocks,
                        version = "Version ${Updater.versionName(act)}", updating = updating, onUpdate = ::update, onCheckUpdate = ::checkUpdate,
                        onAdd = { sheet = if (tab == 0) Sheet.EditStock(null) else Sheet.EditIpo(null) },
                        onStock = { screen = Screen.Stock(it) }, onIpo = { screen = Screen.IpoView(it) }, onLiveIpo = { screen = Screen.LiveIpo(it) })
                    is Screen.Stock -> st.items.firstOrNull { it.id == s.id }?.let { item ->
                        StockScreen(item, st, back = { screen = Screen.Home }, edit = { sheet = Sheet.EditStock(item.id) },
                            remove = { removeStock(item.id) })
                    } ?: run { screen = Screen.Home }
                    is Screen.IpoView -> st.ipos.firstOrNull { it.first == s.id }?.let { (id, ipo) ->
                        IpoScreen(ipo, back = { screen = Screen.Home }, edit = { sheet = Sheet.EditIpo(id) }, remove = { removeIpo(id) },
                            watch = { sheet = Sheet.EditStock(null, ipo) })
                    } ?: run { screen = Screen.Home }
                    is Screen.LiveIpo -> s.ipo.let { ipo ->
                        val saved = st.ipos.firstOrNull { it.second.name == ipo.name }
                        IpoScreen(saved?.second ?: ipo, back = { screen = Screen.Home },
                            edit = { if (saved != null) sheet = Sheet.EditIpo(saved.first) },
                            remove = { if (saved != null) removeIpo(saved.first) },
                            save = if (saved == null) ({ val id = Store.newId(); Store.putIpo(id, IpoTimeline.filled(ipo)); Watcher.start(act); screen = Screen.IpoView(id) }) else null,
                            watch = { sheet = Sheet.EditStock(null, ipo) })
                    }
                }
            }
        }
        when (val sh = sheet) {
            is Sheet.EditStock -> StockSheet(act, sh.id, sh.from) { sheet = null }
            is Sheet.EditIpo -> IpoSheet(sh.id) { sheet = null }
            null -> {}
        }
    }
}

@Composable
fun TopRow(title: String? = null, back: (() -> Unit)? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        if (title != null) Text(title, fontSize = 22.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
        Spacer(Modifier.weight(1f))
        action?.invoke()
    }
}

@Composable
fun Avatar(text: String, size: Int = 44) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(toneFor(text)), contentAlignment = Alignment.Center) {
        Text(text.take(1).uppercase(), color = Color(0xFF1F1F1F), fontWeight = FontWeight.Medium, fontSize = (size * 0.4).sp)
    }
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(8.dp).clip(CircleShape).background(color))

enum class Tone { OK, WARN, BELOW, HIT }
/** BELOW: the last price shown (such as the close) is under the stop, but no fresh price has judged it yet. */
fun toneOf(i: Item): Tone = when {
    i.pos.hit -> Tone.HIT
    i.live != null && i.live!! <= i.pos.stop -> Tone.BELOW
    (i.pos.gapPct() ?: 99.0) < 1.5 -> Tone.WARN
    else -> Tone.OK
}

@Composable
fun Section(title: String) = Text(title, color = pal().mute, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 24.dp, bottom = 4.dp))

fun niceDate(s: String) = runCatching { java.time.LocalDate.parse(s).format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)) }.getOrDefault(s)

/** One line saying how fresh the list is, with a Refresh button beside it. */
@Composable
fun StatusRow(color: Color, text: String, detail: String?, busy: Boolean, onRefresh: () -> Unit) {
    val p = pal()
    Column(Modifier.padding(start = 20.dp, end = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(color)
            Text(text, color = p.mute, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp).weight(1f))
            TextButton(onClick = onRefresh, enabled = !busy) { Text(if (busy) "Refreshing" else "Refresh", fontSize = 13.sp) }
        }
        detail?.let { Text(it, color = p.mute, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = 12.dp)) }
    }
}

@Composable
fun Home(
    st: State, tab: Int, setTab: (Int) -> Unit, batteryOk: Boolean, askBattery: () -> Unit, notifyOk: Boolean, askNotify: () -> Unit,
    live: LiveIpos, reloadIpos: () -> Unit, refreshing: Boolean, refreshStocks: () -> Unit, version: String, updating: Float?, onUpdate: () -> Unit, onCheckUpdate: () -> Unit,
    onAdd: () -> Unit, onStock: (Long) -> Unit, onIpo: (Long) -> Unit, onLiveIpo: (com.stoploss.core.Ipo) -> Unit,
) {
    val p = pal()
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            TopRow("Stop-loss") { IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, "Add") } }
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(50)).background(p.soft).padding(4.dp)) {
                listOf("Stocks", "IPOs").forEachIndexed { i, label ->
                    val on = i == tab
                    Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(50))
                        .background(if (on) MaterialTheme.colorScheme.background else Color.Transparent)
                        .clickable { setTab(i) }, contentAlignment = Alignment.Center) {
                        Text(label, fontWeight = FontWeight.Medium, color = if (on) MaterialTheme.colorScheme.onBackground else p.mute)
                    }
                }
            }
            st.update?.let { u ->
                Card("New version ${u.first}", if (updating != null) "${(updating * 100).toInt()}%" else "Update", onUpdate)
            }
            if (!notifyOk) Card("Notifications are off, so alerts can't reach you", "Turn on", askNotify)
            if (!batteryOk && st.items.isNotEmpty()) Card("Allow alerts in the background", "Allow", askBattery)
        }
        if (tab == 0) {
            val hits = st.items.count { it.pos.hit }
            val near = st.items.count { toneOf(it) == Tone.WARN }
            val below = st.items.count { toneOf(it) == Tone.BELOW }
            item {
                Column(Modifier.padding(20.dp, 16.dp)) {
                    Text("${st.items.size} stock${if (st.items.size == 1) "" else "s"}", fontSize = 40.sp)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Dot(if (hits > 0 || below > 0) p.down else if (near > 0) p.warn else p.up)
                        Text(when {
                            st.items.isEmpty() -> "Tap + to add"
                            hits > 0 -> "$hits stop hit"
                            below > 0 -> "$below below stop"
                            near > 0 -> "$near near stop"
                            else -> "All safe"
                        }, color = p.mute, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
            if (st.items.isNotEmpty()) item {
                val nowS = System.currentTimeMillis() / 1000
                val newest = st.items.mapNotNull { it.at }.maxOrNull()   // time of the newest price, not of the last ask
                val open = Market.isOpen(nowS)
                val late = open && newest != null && nowS - newest > 15 * 60
                StatusRow(
                    color = if (refreshing) p.accent else if (st.problem != null || late) p.down else if (open) p.up else p.mute,
                    text = when {
                        refreshing -> "Refreshing prices"
                        st.problem != null && newest == null -> "Prices not loading"
                        st.problem != null -> "Prices not loading · last price ${clock(newest!!)}"
                        newest == null -> "Getting prices"
                        late -> "Prices delayed · last price ${clock(newest)}"
                        open -> "Live · price at ${clock(newest)}"
                        else -> "Market closed · last price ${clock(newest)}"
                    },
                    detail = if (refreshing) null else plainError(st.problem),
                    busy = refreshing, onRefresh = refreshStocks,
                )
            }
            items(st.items, key = { it.id }) { i -> StockRow(i) { onStock(i.id) } }
            val alerts = st.alerts.filter { it.kind != Kind.STOP_RAISED }.take(3)
            if (alerts.isNotEmpty()) {
                item { Text("Alerts", color = p.mute, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(20.dp, 24.dp, 20.dp, 4.dp)) }
                items(alerts, key = { "a${it.id}" }) { a ->
                    Row(Modifier.padding(20.dp, 10.dp).fillMaxWidth()) {
                        Dot(when (a.kind) { Kind.STOP_HIT -> p.down; Kind.NEAR_STOP -> p.warn; Kind.NEW_HIGH, Kind.TARGET -> p.up; else -> p.accent })
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(a.title, fontWeight = FontWeight.Medium)
                            Text(a.body, color = p.mute, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                        Text(clock(a.ts), color = p.mute, fontSize = 13.sp)
                    }
                }
            }
        } else {
            val savedNames = st.ipos.map { it.second.name }.toSet()
            item {
                Text("IPOs", fontSize = 40.sp, modifier = Modifier.padding(20.dp, 16.dp, 20.dp, 0.dp))
                val at = live.at
                StatusRow(
                    color = if (live.loading) p.accent else if (live.error != null) p.down else if (at != null) p.up else p.mute,
                    text = when {
                        live.loading -> "Loading IPOs"
                        live.error != null -> "IPOs not loading"
                        at != null -> "From ${live.source ?: "NSE"} · updated ${clock(at)}"
                        else -> "Not loaded yet"
                    },
                    detail = if (live.loading) null else live.error ?: if (live.partial) "Only part of NSE's list loaded" else null,
                    busy = live.loading, onRefresh = reloadIpos,
                )
            }
            live.list?.let { list ->
                if (list.isEmpty()) item { Text("No open or upcoming IPOs on NSE", color = p.mute, modifier = Modifier.padding(horizontal = 20.dp)) }
                itemsIndexed(list, key = { i, it -> "l$i${it.name}" }) { _, ipo ->
                    IpoRow(ipo, if (ipo.name in savedNames) "Saved" else null) { onLiveIpo(ipo) }
                }
            }
            if (live.recent.isNotEmpty()) {
                item { Text("Recently listed", color = p.mute, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(20.dp, 24.dp, 20.dp, 4.dp)) }
                itemsIndexed(live.recent, key = { i, it -> "r$i${it.name}" }) { _, ipo -> IpoRow(ipo, ipo.listingGain?.let { "listing ${pct(it)}" } ?: ipo.symbol) { onLiveIpo(ipo) } }
            }
            val mine = st.ipos.filter { live.list?.none { l -> l.name == it.second.name } ?: true }
            if (mine.isNotEmpty()) {
                item { Text("Saved", color = p.mute, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(20.dp, 24.dp, 20.dp, 4.dp)) }
                items(mine, key = { "i${it.first}" }) { (id, ipo) -> IpoRow(ipo, null) { onIpo(id) } }
            }
        }
        item {
            Row(Modifier.padding(20.dp, 32.dp, 20.dp, 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(version, color = p.mute, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onCheckUpdate) { Text("Check for update", fontSize = 13.sp) }
            }
        }
    }
}

@Composable
fun Card(text: String, action: String, onClick: () -> Unit) {
    val p = pal()
    Row(Modifier.padding(20.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.soft).padding(16.dp, 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), fontSize = 15.sp)
        TextButton(onClick = onClick) { Text(action) }
    }
}

@Composable
fun IpoRow(ipo: com.stoploss.core.Ipo, tag: String?, onClick: () -> Unit) {
    val p = pal()
    val ins = IpoScore.preListing(ipo)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(20.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(ipo.name)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(ipo.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(ipoWhen(ipo), ipo.band, tag).joinToString(" · "), color = p.mute, fontSize = 14.sp, maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(ins.score?.toString() ?: ipo.overall?.let { "${fmt(it)}×" } ?: "—", fontWeight = FontWeight.Medium)
            Text(RISK[ins.risk], color = riskColor(ins.risk), fontSize = 14.sp)
        }
    }
}

val RISK = listOf("Low risk", "Medium risk", "High risk")
@Composable fun riskColor(r: Int) = pal().let { listOf(it.up, it.warn, it.down)[r] }

fun ipoWhen(i: com.stoploss.core.Ipo): String {
    val t = today()
    fun d(s: String) = runCatching { java.time.LocalDate.parse(s).format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)) }.getOrDefault(s)
    return when {
        i.listingDate != null && i.listingDate!! <= t -> "Listed ${d(i.listingDate!!)}"
        i.listingDate != null && i.closeDate != null && i.closeDate!! < t -> "Lists ${d(i.listingDate!!)}"
        i.closeDate != null && i.closeDate!! < t -> "Closed"
        i.openDate != null && i.openDate!! > t -> "Opens ${d(i.openDate!!)}"
        i.closeDate == t -> "Closes today"
        i.closeDate != null -> "Till ${d(i.closeDate!!)}"
        i.listingDate != null -> "Lists ${d(i.listingDate!!)}"
        else -> "Dates to come"
    }
}

@Composable
fun StockRow(i: Item, onClick: () -> Unit) {
    val p = pal()
    val price = i.live ?: i.pos.lastPrice
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(20.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(i.symbol)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(i.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Stop ${rupees(i.pos.stop)}", color = p.mute, fontSize = 14.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(price?.let { inr(it) } ?: "—", fontWeight = FontWeight.Medium)
            when (toneOf(i)) {
                Tone.HIT -> Text("Stop hit", color = p.down, fontSize = 14.sp)
                Tone.BELOW -> Text("Below stop", color = p.down, fontSize = 14.sp)
                Tone.WARN -> Text("%.1f%% to stop".format(i.pos.gapPct() ?: 0.0), color = p.warn, fontSize = 14.sp)
                Tone.OK -> { val g = i.pos.gainPct(price); Text(pct(g), color = if ((g ?: 0.0) >= 0) p.up else p.down, fontSize = 14.sp) }
            }
        }
    }
}

@Composable
fun Tile(label: String, value: String, color: Color = MaterialTheme.colorScheme.onBackground, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(pal().soft).padding(14.dp)) {
        Text(label, color = pal().mute, fontSize = 13.sp)
        Text(value, color = color, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun Chart(h: List<Triple<Long, Double, Double>>, color: Color) {
    val p = pal()
    if (h.size < 2) { Spacer(Modifier.height(24.dp)); return }
    Canvas(Modifier.fillMaxWidth().height(180.dp).padding(vertical = 12.dp)) {
        val all = h.flatMap { listOf(it.second, it.third) }
        val mn = all.min(); val mx = all.max(); val span = (mx - mn).takeIf { it > 0 } ?: 1.0
        fun x(i: Int) = i / (h.size - 1f) * size.width
        fun y(v: Double) = ((1 - (v - mn) / span) * (size.height - 8) + 4).toFloat()
        val stop = Path(); val price = Path()
        h.forEachIndexed { i, t ->
            if (i == 0) { stop.moveTo(x(i), y(t.third)); price.moveTo(x(i), y(t.second)) }
            else { stop.lineTo(x(i), y(t.third)); price.lineTo(x(i), y(t.second)) }
        }
        drawPath(stop, p.accent, style = Stroke(3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
        drawPath(price, color, style = Stroke(5f, cap = StrokeCap.Round))
        drawCircle(color, 9f, Offset(x(h.size - 1), y(h.last().second)))
    }
}

@Composable
fun StockScreen(i: Item, st: State, back: () -> Unit, edit: () -> Unit, remove: () -> Unit) {
    val p = pal()
    val price = i.live ?: i.pos.lastPrice
    val gain = i.pos.gainPct(price)
    val tone = toneOf(i)
    val lineColor = if (tone == Tone.HIT || tone == Tone.BELOW || (gain ?: 0.0) < 0) p.down else p.up
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            TopRow(back = back)
            Column(Modifier.padding(horizontal = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(i.symbol, 52)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(i.name, fontWeight = FontWeight.Medium, fontSize = 17.sp)
                        Text("${i.symbol} · ${i.exchange}", color = p.mute, fontSize = 14.sp)
                    }
                }
                Text(price?.let { inr(it) } ?: "—", fontSize = 44.sp, modifier = Modifier.padding(top = 24.dp))
                val pc = i.prevClose
                if (pc != null && price != null) {
                    val d = price - pc
                    Text("${if (d >= 0) "+" else "−"}${inr(abs(d))} (${"%.2f".format(abs(d) / pc * 100)}%) today",
                        color = if (d >= 0) p.up else p.down, fontSize = 15.sp)
                }
                Text("${pct(gain)} since you bought", color = p.mute, fontSize = 14.sp)
                Chart(i.history, lineColor)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tile("Stop", rupees(i.pos.stop), p.accent, Modifier.weight(1f))
                    Tile("To stop", i.pos.gapPct()?.let { "%.1f%%".format(it) } ?: "—",
                        when (tone) { Tone.HIT, Tone.BELOW -> p.down; Tone.WARN -> p.warn; else -> MaterialTheme.colorScheme.onBackground }, Modifier.weight(1f))
                    Tile("High", rupees(i.pos.high), modifier = Modifier.weight(1f))
                }
                i.pos.moneyAtStop()?.let { m ->
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tile("At stop", (if (m >= 0) "+" else "−") + rupees(abs(m)), if (m >= 0) p.up else p.down, Modifier.weight(1f))
                        Tile("Rule", "${if (i.pos.rule.mode == Mode.TRAIL) "Trail" else "Fixed"} ${fmt(currentGap(i.pos))}%" + if (i.auto) " · Auto" else "", modifier = Modifier.weight(2f))
                    }
                } ?: Row(Modifier.padding(top = 8.dp)) {
                    Tile("Rule", "${if (i.pos.rule.mode == Mode.TRAIL) "Trail" else "Fixed"} ${fmt(currentGap(i.pos))}%" + if (i.auto) " · Auto" else "", modifier = Modifier.fillMaxWidth())
                }
                if (i.pos.hit) {
                    Button(onClick = {
                        val cur = Store.item(i.id) ?: return@Button
                        val np = cur.pos.copy(); com.stoploss.core.rearm(np, cur.live ?: np.lastPrice ?: np.buy)
                        Store.put(cur.copy(pos = np))
                    }, Modifier.fillMaxWidth().padding(top = 20.dp).height(48.dp)) { Text("Watch again") }
                }
                Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = edit, Modifier.weight(1f).height(48.dp)) { Text("Edit") }
                    OutlinedButton(onClick = remove, Modifier.weight(1f).height(48.dp)) { Text("Remove", color = p.down) }
                }
                if (i.ipoIssue != null) {
                    val days = runCatching { java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.parse(i.listedOn), java.time.LocalDate.parse(today())).toInt() }.getOrDefault(0)
                    HorizontalDivider(Modifier.padding(top = 28.dp), color = p.line)
                    var daily by remember(i.symbol) { mutableStateOf<List<com.stoploss.core.Candle>?>(null) }
                    LaunchedEffect(i.symbol) {
                        daily = withContext(Dispatchers.IO) { runCatching { com.stoploss.core.Yahoo.daily(i.symbol, i.exchange) }.getOrDefault(emptyList()) }
                    }
                    InsightBlock(IpoScore.holdFromDaily(daily.orEmpty(), price, i.ipoIssue, days), "Hold score")
                }
                Text(i.at?.let { "${clock(it)} · ${i.source}" } ?: "", color = p.mute, fontSize = 13.sp, modifier = Modifier.padding(vertical = 24.dp))
            }
        }
    }
}

@Composable
fun Ring(score: Int?, color: Color) {
    val p = pal()
    Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val s = Stroke(14f, cap = StrokeCap.Round)
            drawArc(p.soft, 0f, 360f, false, style = s)
            drawArc(color, -90f, 360f * (score ?: 0) / 100f, false, style = s)
        }
        Text(score?.toString() ?: "—", fontSize = 24.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun InsightBlock(ins: Insight, label: String) {
    val p = pal()
    val col = when { ins.score == null -> p.mute; ins.score!! >= 70 -> p.up; ins.score!! >= 50 -> p.warn; else -> p.down }
    Column(Modifier.padding(top = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ring(ins.score, col)
            Column(Modifier.padding(start = 18.dp)) {
                Text(label, color = p.mute, fontSize = 14.sp)
                Text(ins.verdict, fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
        }
        Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (0..2).forEach { k ->
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(if (k <= ins.risk) riskColor(ins.risk) else p.soft))
            }
        }
        Text(RISK[ins.risk], color = riskColor(ins.risk), fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        ins.parts.forEach { part ->
            Column(Modifier.padding(top = 12.dp)) {
                Row { Text(part.name, Modifier.weight(1f), fontSize = 14.sp); Text("${part.points}/${part.max}", color = p.mute, fontSize = 14.sp) }
                Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(p.soft)) {
                    Box(Modifier.fillMaxWidth(part.points / part.max.toFloat()).height(6.dp).clip(RoundedCornerShape(3.dp)).background(p.accent))
                }
                Text(part.note, color = p.mute, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun IpoScreen(ipo: com.stoploss.core.Ipo, back: () -> Unit, edit: () -> Unit, remove: () -> Unit, save: (() -> Unit)? = null, watch: (() -> Unit)? = null) {
    val uri = LocalUriHandler.current
    val t = today()
    val steps = IpoTimeline.of(ipo)
    val allotDay = steps.firstOrNull { it.name == "Allotment" }?.date
    val listDay = steps.firstOrNull { it.name == "Listing" }?.date
    val listed = listDay != null && listDay <= t && ipo.listingDate != null
    val p = pal()
    val ins = IpoScore.preListing(ipo)
    val upper = ipo.band?.split('–', '-')?.lastOrNull()?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull()
    val facts = listOfNotNull(
        ipo.band?.let { "Price band" to it },
        if (upper != null && ipo.lot != null) "Min amount" to rupees(upper * ipo.lot!!) else null,
        ipo.overall?.let { "Subscribed" to "${fmt(it)}×" },
        ipo.issuePrice?.let { "Issue price" to inr(it) },
        ipo.listingPrice?.let { "Listed at" to inr(it) },
        ipo.listingGain?.let { "Listing gain" to pct(it) },
        ipo.qib?.let { "QIB" to "${fmt(it)}×" },
        ipo.retail?.let { "Retail" to "${fmt(it)}×" },
        ipo.gmp?.let { "GMP" to "${fmt(it)}%" },
    )
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            TopRow(back = back)
            Column(Modifier.padding(horizontal = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(ipo.name, 52)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(ipo.name, fontWeight = FontWeight.Medium, fontSize = 17.sp)
                        Text(ipoWhen(ipo) + if (ipo.sme) " · SME" else "", color = p.mute, fontSize = 14.sp)
                    }
                }
                InsightBlock(ins, "Score")
                facts.chunked(2).forEach { row ->
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (k, v) -> Tile(k, v, modifier = Modifier.weight(1f)) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (steps.isNotEmpty()) {
                    Section("Dates")
                    steps.forEach { st ->
                        Row(Modifier.padding(vertical = 6.dp)) {
                            Dot(if (st.date <= t) p.up else p.soft)
                            Text(st.name, Modifier.weight(1f).padding(start = 12.dp), fontSize = 15.sp)
                            Text(niceDate(st.date) + if (st.expected) " (expected)" else "", color = p.mute, fontSize = 15.sp)
                        }
                    }
                }
                if (allotDay != null && allotDay <= t && !listed || (listDay != null && listDay <= t && ipo.listingDate != null && (IpoTimeline.daysListed(ipo, java.time.LocalDate.parse(t)) ?: 99) <= 7)) {
                    Section("Check allotment")
                    Text("Opens the official page, where you enter your PAN", color = p.mute, fontSize = 13.sp)
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IpoTimeline.ALLOTMENT_PAGES.take(2).forEach { (n, u) -> OutlinedButton(onClick = { uri.openUri(u) }, Modifier.weight(1f)) { Text(n) } }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IpoTimeline.ALLOTMENT_PAGES.drop(2).forEach { (n, u) -> OutlinedButton(onClick = { uri.openUri(u) }, Modifier.weight(1f)) { Text(n, maxLines = 1) } }
                    }
                }
                if (listDay != null && listDay >= t) {
                    Section(if (listDay == t) "Listing today" else "Listing day ${niceDate(listDay)}")
                    IpoTimeline.LISTING_DAY.forEach { (time, what) ->
                        Row(Modifier.padding(vertical = 5.dp)) {
                            Text(time, Modifier.width(132.dp), color = p.mute, fontSize = 14.sp)
                            Text(what, fontSize = 15.sp)
                        }
                    }
                }
                if (listed && ipo.symbol != null && watch != null) {
                    Button(onClick = watch, Modifier.fillMaxWidth().padding(top = 20.dp).height(48.dp)) { Text("Watch with a stop-loss") }
                }
                if (save != null) {
                    if (!listed) Button(onClick = save, Modifier.fillMaxWidth().padding(top = 20.dp).height(48.dp)) { Text("Save and get date alerts") }
                } else Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = edit, Modifier.weight(1f).height(48.dp)) { Text("Edit") }
                    OutlinedButton(onClick = remove, Modifier.weight(1f).height(48.dp)) { Text("Remove", color = p.down) }
                }
                Text(listOfNotNull("Not advice", ipo.source?.let { "Data from $it" }).joinToString(" · "), color = p.mute, fontSize = 12.sp, modifier = Modifier.padding(vertical = 20.dp))
            }
        }
    }
}
