package com.example.fastaccept

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : Activity() {
    private val bg = 0xfff4f7fa.toInt()
    private val ink = 0xff16283b.toInt()
    private val muted = 0xff5e7183.toInt()
    private val blue = 0xff1765c1.toInt()
    private val teal = 0xff087f6d.toInt()
    private val white = Color.WHITE
    private val border = 0xffdde5ec.toInt()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var page: LinearLayout
    private lateinit var root: LinearLayout
    private var section = "Home"
    private var status: TextView? = null
    private var run: Button? = null
    private var shownUpdate = false
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun text(parent: LinearLayout, value: String, size: Int, color: Int = ink, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(3), 0, dp(3))
        }.also { parent.addView(it) }
    private fun gap(parent: LinearLayout, height: Int = 12) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }
    private fun panel(parent: LinearLayout, color: Int = white): LinearLayout = column().apply {
        background = shape(color, 16, border)
        setPadding(dp(16), dp(13), dp(16), dp(13))
    }.also { parent.addView(it) }
    private fun button(parent: LinearLayout, label: String, color: Int = blue, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(white)
            background = shape(color, 12)
            minHeight = dp(46)
            setOnClickListener { action() }
        }.also { parent.addView(it, LinearLayout.LayoutParams(-1, dp(48))) }
    private fun link(parent: LinearLayout, label: String, action: () -> Unit) =
        text(parent, label, 15, blue, true).apply {
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { action() }
        }
    private fun field(parent: LinearLayout, label: String, value: String, type: Int): EditText {
        text(parent, label, 14, muted)
        return EditText(this).apply {
            inputType = type
            setSingleLine()
            setText(value)
            setTextColor(ink)
            setPadding(dp(12), 0, dp(12), 0)
            background = shape(white, 10, border)
        }.also { parent.addView(it, LinearLayout.LayoutParams(-1, dp(48))) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.load(this)
        Account.load(this)
        Updates.init(this)
        render()
    }
    private fun render() {
        status = null
        run = null
        root = column().apply { setBackgroundColor(bg) }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        page = column().apply { setPadding(dp(18), dp(14), dp(18), dp(20)) }
        scroll.addView(page)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        text(page, "●  FastAccept", 20, blue, true)
        gap(page, 12)
        if (!Account.signedIn(this)) {
            signIn()
            return
        }
        if (Updates.available) {
            val update = panel(page, 0xffe5f0ff.toInt())
            text(update, if (Updates.required()) "Update required" else "Update available", 17, blue, true)
            button(update, "Install update") { Updates.install(this) }
            gap(page)
        }
        when (section) {
            "Home" -> home()
            "Activity" -> activity()
            "Settings" -> settings()
            "Ride rules" -> rules()
        }
        val nav = LinearLayout(this).apply {
            setBackgroundColor(white)
            setPadding(dp(8), dp(4), dp(8), dp(8))
        }
        for (name in listOf("Home", "Activity", "Settings")) {
            nav.addView(Button(this).apply {
                text = name
                isAllCaps = false
                setTextColor(if (section == name || section == "Ride rules" && name == "Settings") blue else muted)
                background = shape(white, 8)
                setOnClickListener { section = name; render() }
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        root.addView(nav)
        updateStatus()
    }
    private fun signIn() {
        text(page, "Welcome to FastAccept", 27, ink, true)
        text(page, "Sign in to manage your ride scanning.", 15, muted)
        gap(page, 20)
        val email = field(page, "Email", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        gap(page, 12)
        val password = field(page, "Password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        gap(page, 18)
        val message = text(page, "", 14, muted)
        fun submit(register: Boolean) {
            Account.login(this, email.text.toString().trim(), password.text.toString(), register) { result ->
                runOnUiThread {
                    password.text.clear()
                    if (Account.signedIn(this)) { section = "Home"; render() }
                    else message.text = result
                }
            }
        }
        button(page, "Sign in") { submit(false) }
        link(page, "Create account") { submit(true) }
    }
    private fun home() {
        text(page, "Home", 28, ink, true)
        text(page, "Your ride scanning dashboard", 15, muted)
        gap(page)
        val scan = panel(page, 0xffe5f5f0.toInt())
        status = text(scan, "", 18, teal, true)
        text(scan, "Watch for matching ride offers.", 14, ink)
        gap(scan, 10)
        run = button(scan, "Start scanning", teal) {
            if (!Config.enabled && Updates.required())
                Toast.makeText(this, "Install the required update first", Toast.LENGTH_LONG).show()
            else if (!Config.enabled && FastAcceptService.instance == null)
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            else if (!Config.enabled && !Account.active())
                Toast.makeText(this, "Access is inactive. Refresh access in Settings.", Toast.LENGTH_LONG).show()
            else if (!Config.setEnabled(this, !Config.enabled))
                Toast.makeText(this, "Save valid ride rules first", Toast.LENGTH_LONG).show()
            updateStatus()
        }
        gap(page, 18)
        text(page, "Ride rules", 19, ink, true)
        val r = Config.rules
        val card = panel(page)
        text(card, "Minimum fare    ${r.minFare?.let { "₹${it.toInt()}" } ?: "—"}", 16, ink, true)
        text(card, "Pickup  ${r.maxPickupKm ?: "—"} km  ·  Trip  ${r.maxTripKm ?: "Any"} km", 14, muted)
        link(card, "Edit rules") { section = "Ride rules"; render() }
        gap(page, 18)
        text(page, "Recent activity", 19, ink, true)
        val recent = panel(page)
        val latest = text(recent, "Loading recent activity…", 14, muted)
        val currentPage = page
        Account.activity(this) { rows ->
            runOnUiThread {
                if (page !== currentPage) return@runOnUiThread
                latest.text = when {
                    rows == null -> "Activity is currently unavailable."
                    rows.length() == 0 -> "No ride activity yet."
                    else -> {
                        val row = rows.getJSONObject(0)
                        val fare = (row.getLong("base_paise") + row.getLong("bonus_paise")) / 100.0
                        val latency = if (row.isNull("latency_us")) "" else " · ${row.getLong("latency_us") / 1000.0} ms"
                        "₹${"%.2f".format(java.util.Locale.US, fare)} · ${row.getDouble("trip_km")} km$latency"
                    }
                }
            }
        }
        link(recent, "View activity") { section = "Activity"; render() }
    }
    private fun updateStatus() {
        status?.text = when {
            !Account.active() -> "Access inactive"
            FastAcceptService.instance == null -> "Accessibility required"
            Updates.required() -> "Update required"
            Config.enabled -> if (Config.preview) "Preview active" else "Scanning active"
            else -> "Scanning paused"
        }
        run?.text = when {
            Updates.required() -> "Update required"
            Config.enabled -> "Pause scanning"
            FastAcceptService.instance == null -> "Enable accessibility"
            else -> "Start scanning"
        }
    }
    private fun activity() {
        text(page, "Activity", 28, ink, true)
        text(page, "Recent ride clicks and latency", 15, muted)
        gap(page)
        val list = panel(page)
        val currentPage = page
        val loading = text(list, "Loading activity…", 14, muted)
        fun load() {
            Account.activity(this) { rows ->
                runOnUiThread {
                    if (page !== currentPage) return@runOnUiThread
                    list.removeAllViews()
                    if (rows == null) text(list, "Couldn’t load activity.", 15, muted)
                    else if (rows.length() == 0) text(list, "No ride activity yet.", 15, muted)
                    else for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        val fare = (row.getLong("base_paise") + row.getLong("bonus_paise")) / 100.0
                        text(list, "₹${"%.2f".format(java.util.Locale.US, fare)}", 20, ink, true)
                        text(list, "${row.getDouble("pickup_km")} km pickup · ${row.getDouble("trip_km")} km trip", 14, muted)
                        val latency = if (row.isNull("latency_us")) "—" else "${row.getLong("latency_us") / 1000.0} ms"
                        text(list, "${if (row.getString("status") == "dispatched") "Click dispatched" else "Click failed"} · $latency", 13, blue)
                        gap(list, 12)
                    }
                    link(list, "Refresh") { load() }
                }
            }
        }
        load()
    }
    private fun settings() {
        text(page, "Settings", 28, ink, true)
        text(page, "Preferences and account", 15, muted)
        gap(page)
        val rules = panel(page)
        text(rules, "Ride rules", 18, ink, true)
        link(rules, "Edit ride rules") { section = "Ride rules"; render() }
        gap(page)
        val account = panel(page)
        text(account, "Account", 18, ink, true)
        text(account, if (Account.active()) "Access active" else "Access inactive", 14, teal)
        link(account, "Refresh access") {
            Account.refresh(this, true) { result -> runOnUiThread { Toast.makeText(this, result, Toast.LENGTH_SHORT).show(); render() } }
        }
        gap(page)
        val diagnostics = panel(page)
        text(diagnostics, "Diagnostics", 18, ink, true)
        toggle(diagnostics, "Preview only (no taps)", Config.preview) { Config.setPreview(this, it) }
        toggle(diagnostics, "Detailed logs", Config.verbose) { Config.setVerbose(this, it) }
        link(diagnostics, "Copy diagnostic logs") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FastAccept logs", LogStore.dump()))
        }
        link(diagnostics, "Clear local statistics") { LogStore.clear() }
        gap(page)
        link(page, "Check for updates") {
            Updates.checkNow(this)
            Toast.makeText(this, "Checking for updates", Toast.LENGTH_SHORT).show()
        }
        gap(page)
        link(page, "Sign out") {
            Config.setEnabled(this, false)
            Account.logout(this)
            section = "Home"
            render()
        }
    }
    private fun toggle(parent: LinearLayout, label: String, checked: Boolean, change: (Boolean) -> Unit) {
        parent.addView(Switch(this).apply {
            text = label
            setTextColor(ink)
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        })
    }
    private fun rules() {
        text(page, "Ride rules", 28, ink, true)
        val r = Config.rules
        val number = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        val pkg = field(page, "Target package", r.packageName, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val fare = field(page, "Minimum fare (₹)", r.minFare?.toString().orEmpty(), number)
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Total including bonus", "Base fare only"))
            setSelection(if (r.fareMode == FareMode.BASE) 1 else 0)
        }.also { page.addView(it) }
        val pickup = field(page, "Maximum pickup (km)", r.maxPickupKm?.toString().orEmpty(), number)
        val minTrip = field(page, "Minimum trip (km, optional)", r.minTripKm?.toString().orEmpty(), number)
        val maxTrip = field(page, "Maximum trip (km, optional)", r.maxTripKm?.toString().orEmpty(), number)
        gap(page)
        button(page, "Save rules and pause") {
            fun value(e: EditText): Double? {
                val s = e.text.toString().trim()
                return if (s.isEmpty()) null else s.toDoubleOrNull() ?: Double.NaN
            }
            val rules = RideRules(pkg.text.toString().trim(), value(fare), value(pickup), value(minTrip), value(maxTrip),
                if (mode.selectedItemPosition == 1) FareMode.BASE else FareMode.TOTAL)
            if (Config.saveRules(this, rules)) { section = "Home"; render() }
            else Toast.makeText(this, "Check your fare and distance limits", Toast.LENGTH_LONG).show()
        }
        link(page, "Cancel") { section = "Home"; render() }
    }
    private val refresh = object : Runnable {
        override fun run() {
            updateStatus()
            if (Updates.available != shownUpdate) {
                shownUpdate = Updates.available
                if (Account.signedIn(this@MainActivity)) render()
            }
            handler.postDelayed(this, 1000)
        }
    }
    override fun onResume() {
        super.onResume()
        Updates.init(this)
        Account.refresh(this, true) { runOnUiThread { updateStatus() } }
        handler.removeCallbacks(refresh)
        refresh.run()
    }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
}
