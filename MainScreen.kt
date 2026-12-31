package com.mustakim.geminiquad

import android.content.Context
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

/** Four permanent slots, one per box. A swap only changes their bounds and scale. */
private class BoxHost(context: Context, val pool: WebViewPoolManager) : ViewGroup(context) {
    private val d = resources.displayMetrics.density
    private val slots = List(4) { FrameLayout(context) }
    private val covers = List(4) { TextView(context) }
    private var state: Settings? = null
    private var collapsed = false
    var onSwap: (Int) -> Unit = {}
    var onMenu: (Int) -> Unit = {}

    private val ticker = object : Runnable {
        override fun run() { labels(); postDelayed(this, 2000) }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(ticker) }
    override fun onDetachedFromWindow() { removeCallbacks(ticker); super.onDetachedFromWindow() }

    init {
        slots.forEachIndexed { id, slot ->
            slot.clipToOutline = true
            slot.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, 16 * d)
            }
            slot.foreground = GradientDrawable().apply {
                cornerRadius = 16 * d
                setStroke(d.toInt().coerceAtLeast(1), 0xFF2A2C32.toInt())
            }
            covers[id].apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                setTextColor(-1)
                textSize = 11f
                setPadding(0, 0, 0, (8 * d).toInt())
                setOnClickListener { onSwap(id) }
                setOnLongClickListener { onMenu(id); true }
            }
            slot.addView(covers[id], FrameLayout.LayoutParams(-1, -1))
            addView(slot)
        }
    }

    fun update(s: Settings, hideRail: Boolean) {
        state = s
        collapsed = hideRail
        s.boxes.forEach { box ->
            val web = pool.get(box)
            if (web.parent !== slots[box.id]) {
                (web.parent as? ViewGroup)?.removeView(web)
                slots[box.id].addView(web, 0, FrameLayout.LayoutParams(1, 1))
            }
        }
        labels()
        requestLayout()
    }

    private fun labels() {
        val s = state ?: return
        s.boxes.forEach { box ->
            val web = pool.views[box.id] ?: return@forEach
            val main = box.id == s.order[0]
            val cover = covers[box.id]
            cover.visibility = if (main) GONE else VISIBLE
            val status = if (web.progress < 100) "Loading" else "Ready"
            cover.text = if (s.lowRam) "${box.label}\n$status" else box.label
            cover.setBackgroundColor(if (s.lowRam) 0xFF000000.toInt() else 0)
            web.visibility = if (!main && s.lowRam) INVISIBLE else VISIBLE
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        val s = state ?: return
        val gap = (6 * d).toInt()
        val rail = (w * 0.21f).toInt().coerceIn((68 * d).toInt(), (92 * d).toInt())
        val mainW = if (collapsed) w else w - rail - gap
        val sideH = (h - 2 * gap) / 3
        s.order.forEachIndexed { position, id ->
            val main = position == 0
            val web = pool.views[id] ?: return@forEachIndexed
            // Every page keeps the main size, so scroll position survives a swap.
            web.layoutParams.width = mainW
            web.layoutParams.height = h
            val scale = if (main) 1f else rail.toFloat() / mainW
            web.pivotX = 0f
            web.pivotY = 0f
            web.scaleX = scale
            web.scaleY = scale
            slots[id].visibility = if (!main && collapsed) INVISIBLE else VISIBLE
            slots[id].measure(
                MeasureSpec.makeMeasureSpec(if (main) mainW else rail, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(if (main) h else sideH, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val s = state ?: return
        val gap = (6 * d).toInt()
        s.order.forEachIndexed { position, id ->
            val slot = slots[id]
            val x = if (position == 0) r - l - slot.measuredWidth else 0
            val y = if (position == 0) 0 else (position - 1) * ((b - t - 2 * gap) / 3 + gap)
            slot.layout(x, y, x + slot.measuredWidth, y + slot.measuredHeight)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    s: Settings, prefs: BoxPreferences, pool: WebViewPoolManager,
    blocked: Int?, dismissTip: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var collapsed by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Int?>(null) }
    var version by remember { mutableIntStateOf(0) }
    fun setUa(box: Box, mode: UaMode) {
        scope.launch { prefs.setUa(box.id, mode) }
        pool.applyUa(box.copy(ua = mode))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
            .imePadding()
            .padding(4.dp)
    ) {
        AndroidView(
            factory = { BoxHost(it, pool) },
            modifier = Modifier.fillMaxSize(),
            update = { host ->
                version // re-run after a session is cleared
                host.onMenu = { menu = it }
                host.onSwap = { id ->
                    val order = s.order.toMutableList()
                    val i = order.indexOf(id)
                    order[i] = order[0]
                    order[0] = id
                    scope.launch { prefs.setOrder(order) }
                }
                host.update(s, collapsed)
            }
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .size(14.dp, 48.dp)
                .background(Color(0xCC2A2C32))
                .clickable { collapsed = !collapsed },
            contentAlignment = Alignment.Center
        ) { Text(if (collapsed) "›" else "‹", color = Color.White) }

        blocked?.let { id ->
            val box = s.boxes[id]
            val desktop = box.ua == UaMode.DESKTOP
            Card(Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (desktop) "Google blocked embedded sign-in on this device."
                        else "Google blocked sign-in for ${box.label}. Desktop Chrome may help.")
                    Row {
                        if (!desktop) TextButton(onClick = { setUa(box, UaMode.DESKTOP); dismissTip() }) {
                            Text("Switch and reload")
                        }
                        TextButton(onClick = dismissTip) { Text("Dismiss") }
                    }
                }
            }
        }
    }

    menu?.let { id ->
        val box = s.boxes[id]
        var name by remember(id) { mutableStateOf(box.label) }
        var confirm by remember(id) { mutableStateOf(false) }
        ModalBottomSheet(onDismissRequest = { menu = null }, containerColor = Color(0xFF0E0F12)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, label = { Text("Box name") }, singleLine = true)
                TextButton(onClick = { scope.launch { prefs.setLabel(id, name) } }) { Text("Rename box") }
                TextButton(onClick = { pool.views[id]?.loadUrl(box.homeUrl); menu = null }) { Text("Reload home") }
                Text("User-Agent")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    UaMode.entries.forEach { mode ->
                        FilterChip(box.ua == mode, { setUa(box, mode) },
                            { Text(mode.name.lowercase()) }, Modifier.padding(end = 6.dp))
                    }
                }
                Text("Home account")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(null, 0, 1, 2, 3).forEach { n ->
                        FilterChip(box.account == n, {
                            scope.launch { prefs.setAccount(id, n) }
                            pool.views[id]?.loadUrl(box.copy(account = n).homeUrl)
                        }, { Text(if (n == null) "default" else "u/$n") }, Modifier.padding(end = 6.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Low-RAM mode", Modifier.weight(1f))
                    Switch(s.lowRam, { scope.launch { prefs.setLowRam(it) } })
                }
                TextButton(onClick = { confirm = true }) { Text("Clear session data", color = Color(0xFFFF6B6B)) }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clear ${box.label}?") },
            text = { Text("This signs this box out and deletes its data.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    menu = null
                    pool.clearSession(box) { version++ }
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}
