package com.stoploss.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stoploss.core.Advisor
import com.stoploss.core.Ipo
import com.stoploss.core.Mode
import com.stoploss.core.Position
import com.stoploss.core.Rule
import com.stoploss.core.Yahoo
import com.stoploss.core.applyEdit
import com.stoploss.core.fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SYMBOL = Regex("^[A-Z0-9&\\-]{1,20}$")
private val DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
private fun d(s: String) = s.trim().toDoubleOrNull()
private fun n(x: Double?) = x?.let { fmt(it) } ?: ""

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, number: Boolean = true,
          enabled: Boolean = true, caps: Boolean = false) {
    OutlinedTextField(value, onChange, modifier, enabled = enabled, singleLine = true, label = { Text(label) },
        shape = RoundedCornerShape(12.dp),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text,
            capitalization = if (caps) KeyboardCapitalization.Characters else KeyboardCapitalization.None))
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val p = pal()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.soft).padding(4.dp)) {
        options.forEachIndexed { i, o ->
            Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(10.dp))
                .background(if (i == selected) MaterialTheme.colorScheme.background else Color.Transparent)
                .clickable { onSelect(i) }, contentAlignment = Alignment.Center) {
                Text(o, fontWeight = FontWeight.Medium, color = if (i == selected) MaterialTheme.colorScheme.primary else p.mute)
            }
        }
    }
}

@Composable
fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit, content: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text(label, Modifier.weight(1f), fontSize = 16.sp)
            Switch(on, set)
        }
        if (on && content != null) content()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StockSheet(act: MainActivity, id: Long?, from: Ipo? = null, close: () -> Unit) {
    val existing = id?.let { Store.item(it) }
    val r = existing?.pos?.rule
    val fromIssue = from?.band?.split('–', '-')?.lastOrNull()?.filter { it.isDigit() || it == '.' }?.toDoubleOrNull()
    var sym by rememberSaveable { mutableStateOf(existing?.symbol ?: from?.symbol?.uppercase() ?: "") }
    var name by rememberSaveable { mutableStateOf(existing?.name ?: from?.name ?: "") }
    var query by rememberSaveable { mutableStateOf(from?.name ?: "") }
    var hits by remember { mutableStateOf<List<Yahoo.Hit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var bse by rememberSaveable { mutableStateOf(existing?.exchange == "BSE") }
    var buy by rememberSaveable { mutableStateOf(n(existing?.pos?.buy)) }
    var qty by rememberSaveable { mutableStateOf(n(existing?.pos?.qty)) }
    var auto by rememberSaveable { mutableStateOf(existing?.auto ?: true) }
    var stop by rememberSaveable { mutableStateOf(n(r?.stopPct ?: 7.0)) }
    var trail by rememberSaveable { mutableStateOf((r?.mode ?: Mode.TRAIL) == Mode.TRAIL) }
    var tOn by rememberSaveable { mutableStateOf(r == null || r.targetPct != null) }
    var t by rememberSaveable { mutableStateOf(n(r?.targetPct ?: 14.0)) }
    var bOn by rememberSaveable { mutableStateOf(r == null || r.breakevenPct != null) }
    var b by rememberSaveable { mutableStateOf(n(r?.breakevenPct ?: 7.0)) }
    var gOn by rememberSaveable { mutableStateOf(r == null || r.tiers.isNotEmpty()) }
    var g1 by rememberSaveable { mutableStateOf(n(r?.tiers?.firstOrNull()?.first ?: 14.0)) }
    var g2 by rememberSaveable { mutableStateOf(n(r?.tiers?.firstOrNull()?.second ?: 4.0)) }
    var cOn by rememberSaveable { mutableStateOf(r?.closeOnly ?: false) }
    var iOn by rememberSaveable { mutableStateOf(existing?.ipoIssue != null || from != null) }
    var issue by rememberSaveable { mutableStateOf(n(existing?.ipoIssue ?: fromIssue)) }
    var listed by rememberSaveable { mutableStateOf(existing?.listedOn ?: from?.listingDate ?: "") }
    var more by rememberSaveable { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        val q = query.trim()
        if (existing != null || q.length < 2 || q == name) { hits = emptyList(); return@LaunchedEffect }
        delay(400)
        searching = true
        hits = withContext(Dispatchers.IO) { runCatching { Yahoo.search(q) }.getOrDefault(emptyList()) }
        searching = false
    }

    fun pick(h: Yahoo.Hit) {
        sym = h.symbol; bse = h.exchange == "BSE"; name = h.name; query = h.name; hits = emptyList()
    }

    // Fill "Bought at" with today's price once a stock is picked, if it's still empty.
    LaunchedEffect(sym, bse) {
        if (existing != null || sym.isBlank() || buy.isNotBlank()) return@LaunchedEffect
        val q = withContext(Dispatchers.IO) { runCatching { Yahoo.fetch(sym, if (bse) "BSE" else "NSE") }.getOrNull() }
        if (q != null && buy.isBlank()) buy = fmt(com.stoploss.core.r2(q.price))
    }

    LaunchedEffect(sym, bse, auto) {
        val s = sym.trim().uppercase()
        if (!auto || !SYMBOL.matches(s)) return@LaunchedEffect
        delay(600)
        val sug = withContext(Dispatchers.IO) {
            runCatching { Advisor.suggest(Yahoo.daily(s, if (bse) "BSE" else "NSE")) }.getOrElse { Advisor.suggest(emptyList()) }
        }
        stop = fmt(sug.stopPct); t = fmt(sug.targetPct); b = fmt(sug.breakevenPct); g1 = fmt(sug.tier.first); g2 = fmt(sug.tier.second)
    }

    fun save(): String? {
        val s = sym.trim().uppercase()
        if (existing == null && !SYMBOL.matches(s)) return "Pick a company from the list"
        val bp = d(buy)?.takeIf { it > 0 } ?: return "Enter the buy price"
        val q = if (qty.isBlank()) null else d(qty)?.takeIf { it > 0 } ?: return "Check the quantity"
        val sp = d(stop)?.takeIf { it >= 0.5 && it <= 50 } ?: return "Stop must be 0.5 to 50%"
        if (tOn && (d(t) ?: 0.0) <= 0) return "Profit alert must be above 0%"
        if (bOn && (d(b) ?: 0.0) <= 0) return "Break-even must be above 0%"
        if (gOn && ((d(g1) ?: 0.0) <= 0 || (d(g2) ?: 0.0) !in 0.5..50.0)) return "Check the tighten values"
        val rule = try {
            Rule(sp, if (trail) Mode.TRAIL else Mode.FIXED,
                if (tOn) d(t) ?: return "Check the profit %" else null,
                if (bOn) d(b) ?: return "Check the break-even %" else null,
                if (gOn) listOf((d(g1) ?: return "Check the tighten values") to (d(g2) ?: return "Check the tighten values")) else emptyList(),
                closeOnly = cOn)
        } catch (e: IllegalArgumentException) { return e.message ?: "Check the values" }
        val iss = if (iOn) d(issue)?.takeIf { it > 0 } ?: return "Enter the issue price" else null
        if (iOn && listed.isNotBlank() && !DATE.matches(listed.trim())) return "Date like 2026-12-24"
        if (existing == null) {
            Store.put(Item(Store.newId(), s, if (bse) "BSE" else "NSE", name.ifBlank { s }, auto, iss, listed.trim().ifBlank { null }, Position.new(s, bp, rule, q)))
        } else {
            val cur = Store.item(existing.id) ?: existing // latest price and history
            val p = cur.pos.copy()
            applyEdit(p, bp, rule, q)
            Store.put(cur.copy(auto = auto, ipoIssue = iss, listedOn = listed.trim().ifBlank { null }, pos = p))
        }
        Watcher.start(act)
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { Checker.check(act, minGap = 0) }; Watcher.plan(act) }
        return null
    }

    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (existing == null) "Add stock" else existing.symbol, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            if (existing == null) {
                Field(query, { query = it; if (it != name) { sym = ""; name = "" } }, "Search company", Modifier.fillMaxWidth(), number = false)
                if (searching) Text("Searching", color = pal().mute, fontSize = 14.sp)
                hits.take(6).forEach { h ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { pick(h) }.padding(12.dp, 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Avatar(h.name, 36)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(h.name, fontWeight = FontWeight.Medium, maxLines = 1)
                            Text("${h.symbol} · ${h.exchange}", color = pal().mute, fontSize = 13.sp)
                        }
                    }
                }
                if (!searching && hits.isEmpty() && query.trim().length >= 2 && sym.isBlank())
                    Text("No match", color = pal().mute, fontSize = 13.sp)
                if (sym.isNotBlank()) Text("$sym · ${if (bse) "BSE" else "NSE"}", color = pal().accent, fontWeight = FontWeight.Medium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(buy, { buy = it }, "Bought at ₹", Modifier.weight(1f))
                Field(qty, { qty = it }, "Qty", Modifier.weight(1f))
            }
            Segmented(listOf("Auto", "Manual"), if (auto) 0 else 1) { auto = it == 0 }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(stop, { stop = it }, "Stop %", Modifier.weight(1f), enabled = !auto)
                Box(Modifier.weight(1f)) { Segmented(listOf("Trail", "Fixed"), if (trail) 0 else 1) { trail = it == 0 } }
            }
            androidx.compose.material3.TextButton(onClick = { more = !more }) { Text(if (more) "Fewer options" else "More options") }
            if (more) {
            Toggle("Profit alert", tOn, { tOn = it }) { Field(t, { t = it }, "At + %", Modifier.fillMaxWidth(), enabled = !auto) }
            Toggle("Break-even lock", bOn, { bOn = it }) { Field(b, { b = it }, "After + %", Modifier.fillMaxWidth(), enabled = !auto) }
            Toggle("Tighten in profit", gOn, { gOn = it }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field(g1, { g1 = it }, "After + %", Modifier.weight(1f), enabled = !auto)
                    Field(g2, { g2 = it }, "Stop %", Modifier.weight(1f), enabled = !auto)
                }
            }
            Toggle("Candle close only", cOn, { cOn = it })
            Toggle("Listed IPO", iOn, { iOn = it }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field(issue, { issue = it }, "Issue ₹", Modifier.weight(1f))
                    Field(listed, { listed = it }, "Listed (yyyy-mm-dd)", Modifier.weight(1f), number = false)
                }
            }
            }
            err?.let { Text(it, color = pal().down, fontSize = 14.sp) }
            Button(onClick = { err = save(); if (err == null) close() }, Modifier.fillMaxWidth().height(52.dp)) {
                Text(if (existing == null) "Start watching" else "Save")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IpoSheet(id: Long?, close: () -> Unit) {
    val e = id?.let { k -> Store.state.value.ipos.firstOrNull { it.first == k }?.second }
    var name by rememberSaveable { mutableStateOf(e?.name ?: "") }
    var band by rememberSaveable { mutableStateOf(e?.band ?: "") }
    var lot by rememberSaveable { mutableStateOf(e?.lot?.toString() ?: "") }
    var open by rememberSaveable { mutableStateOf(e?.openDate ?: "") }
    var shut by rememberSaveable { mutableStateOf(e?.closeDate ?: "") }
    var allot by rememberSaveable { mutableStateOf(e?.allotmentDate ?: "") }
    var list by rememberSaveable { mutableStateOf(e?.listingDate ?: "") }
    var qib by rememberSaveable { mutableStateOf(n(e?.qib)) }
    var nii by rememberSaveable { mutableStateOf(n(e?.nii)) }
    var ret by rememberSaveable { mutableStateOf(n(e?.retail)) }
    var all by rememberSaveable { mutableStateOf(n(e?.overall)) }
    var gmp by rememberSaveable { mutableStateOf(n(e?.gmp)) }
    var pe by rememberSaveable { mutableStateOf(n(e?.pe)) }
    var ipe by rememberSaveable { mutableStateOf(n(e?.industryPe)) }
    var rg by rememberSaveable { mutableStateOf(n(e?.revenueGrowth)) }
    var pg by rememberSaveable { mutableStateOf(n(e?.profitGrowth)) }
    var fresh by rememberSaveable { mutableStateOf(e?.freshShare?.let { fmt(Math.round(it * 100).toDouble()) } ?: "") }
    var sme by rememberSaveable { mutableStateOf(e?.sme ?: false) }
    var err by remember { mutableStateOf<String?>(null) }

    fun save(): String? {
        if (name.isBlank()) return "Enter the name"
        for (x in listOf(open, shut, allot, list)) if (x.isNotBlank() && !DATE.matches(x.trim())) return "Dates like 2026-12-24"
        val nums = listOf(qib, nii, ret, all, gmp, pe, ipe, rg, pg, fresh, lot)
        if (nums.any { it.isNotBlank() && d(it) == null }) return "Check the numbers"
        val ipo = Ipo(name.trim(), band.trim().ifBlank { null }, d(lot)?.toInt(), open.trim().ifBlank { null }, shut.trim().ifBlank { null },
            allot.trim().ifBlank { null }, list.trim().ifBlank { null }, d(qib), d(nii), d(ret), d(all), d(gmp), d(pe), d(ipe), d(rg), d(pg),
            d(fresh)?.let { if (it > 1) it / 100 else it }, sme)
        Store.putIpo(id ?: Store.newId(), ipo)
        return null
    }

    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()).imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (e == null) "Add IPO" else e.name, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Field(name, { name = it }, "Name", Modifier.fillMaxWidth(), number = false)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(band, { band = it }, "Price band", Modifier.weight(1f), number = false)
                Field(lot, { lot = it }, "Lot", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(open, { open = it }, "Opens", Modifier.weight(1f), number = false)
                Field(shut, { shut = it }, "Closes", Modifier.weight(1f), number = false)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(allot, { allot = it }, "Allotment", Modifier.weight(1f), number = false)
                Field(list, { list = it }, "Listing", Modifier.weight(1f), number = false)
            }
            Text("Subscribed ×", color = pal().mute, fontSize = 14.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(qib, { qib = it }, "QIB", Modifier.weight(1f))
                Field(nii, { nii = it }, "NII", Modifier.weight(1f))
                Field(ret, { ret = it }, "Retail", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(all, { all = it }, "Total", Modifier.weight(1f))
                Field(gmp, { gmp = it }, "GMP %", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(pe, { pe = it }, "P/E", Modifier.weight(1f))
                Field(ipe, { ipe = it }, "Industry P/E", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(rg, { rg = it }, "Revenue %", Modifier.weight(1f))
                Field(pg, { pg = it }, "Profit %", Modifier.weight(1f))
            }
            Field(fresh, { fresh = it }, "Fresh issue %", Modifier.fillMaxWidth())
            Toggle("SME", sme, { sme = it })
            err?.let { Text(it, color = pal().down, fontSize = 14.sp) }
            Button(onClick = { err = save(); if (err == null) close() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Save") }
            Spacer(Modifier.height(24.dp))
        }
    }
}
