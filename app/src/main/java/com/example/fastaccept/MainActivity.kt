package com.example.fastaccept

import android.app.Activity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.slider.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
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
    private val regular by lazy { resources.getFont(R.font.arimo_regular) }
    private val heavy by lazy { resources.getFont(R.font.arimo_bold) }
    private val pale = 0xffe5f0ff.toInt()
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
            typeface = if (bold) heavy else regular
            includeFontPadding = false
            letterSpacing = 0f
            setPadding(0, dp(3), 0, dp(3))
        }.also { parent.addView(it) }
    private fun gap(parent: LinearLayout, height: Int = 12) {
        parent.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }
    private fun panel(parent: LinearLayout, color: Int = white): LinearLayout = column().apply {
        background = shape(color, if (color == white) 17 else 19, if (color == white) border else 0xffc6e7db.toInt())
        setPadding(dp(16), dp(13), dp(16), dp(13))
    }.also { parent.addView(it) }
    private fun button(parent: LinearLayout, label: String, color: Int = blue, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            typeface = heavy
            textSize = 16f
            letterSpacing = 0f
            stateListAnimator = null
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
        text(parent, label, 14, ink, true)
        gap(parent, 5)
        return EditText(this).apply {
            inputType = type
            setSingleLine()
            typeface = regular
            textSize = 15f
            setHintTextColor(muted)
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
        root.setOnApplyWindowInsetsListener { view, insets ->
            @Suppress("DEPRECATION")
            view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val bars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(bars, bars)
        }
        if (!Account.signedIn(this)) {
            signIn()
            return
        }
        val brand = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        brand.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.brand_mark)
            contentDescription = null
        }, LinearLayout.LayoutParams(dp(30), dp(30)))
        brand.addView(View(this), LinearLayout.LayoutParams(dp(9), 1))
        text(brand, "FastAccept", 21, ink, true)
        page.addView(brand)
        gap(page, 14)
        if (Updates.available) {
            val update = panel(page, 0xffe5f0ff.toInt())
            text(update, if (Updates.required()) "Update required" else "Update available", 17, blue, true)
            button(update, "Download update") { Updates.install(this) }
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
        for ((name, icon) in listOf("Home" to R.drawable.ic_home, "Activity" to R.drawable.ic_activity,
            "Settings" to R.drawable.ic_settings)) {
            val selected = section == name || section == "Ride rules" && name == "Settings"
            val color = if (selected) blue else muted
            val item = column().apply {
                gravity = android.view.Gravity.CENTER

                isSelected = selected
                setOnClickListener { section = name; render() }
            }
            item.addView(android.widget.ImageView(this).apply {
                background = shape(if (selected) pale else white, 14)
                setPadding(dp(15), dp(4), dp(15), dp(4))
                setImageResource(icon)
                setColorFilter(color)
                contentDescription = null
            }, LinearLayout.LayoutParams(dp(50), dp(28)))
            text(item, name, 12, color, selected).apply {
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            nav.addView(item, LinearLayout.LayoutParams(0, dp(54), 1f))
        }
        divider(root)
        root.addView(nav)
        updateStatus()
    }
    private fun signIn() {
        gap(page, 34)
        page.addView(ImageView(this).apply { setImageResource(R.drawable.brand_mark) }, dp(54), dp(54))
        gap(page, 14)
        text(page, "Welcome to FastAccept", 27, ink, true)
        text(page, "Sign in to manage your ride scanning.", 15, muted)
        gap(page, 20)
        val email = field(page, "Email", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        email.hint = "you@example.com"
        gap(page, 12)
        val password = field(page, "Password", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        password.hint = "Enter password"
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
        link(page, "New here? Create account") { submit(true) }.gravity = Gravity.CENTER
    }
    private fun row(parent: LinearLayout) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    private fun View.expand() { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
    private fun divider(parent: LinearLayout) {
        parent.addView(View(this).apply { setBackgroundColor(border) }, -1, dp(1))
    }
    private fun heading(title: String, label: String, destination: String) {
        gap(page, 10)
        val line = row(page)
        text(line, title, 19, ink, true).expand()
        link(line, label) { section = destination; render() }.apply {
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
    }
    private fun number(n: Double) = java.math.BigDecimal.valueOf(n).stripTrailingZeros().toPlainString()
    private fun metrics(): List<Pair<String, String>> {
        val r = Config.rules
        return listOf("Minimum fare" to (r.minFare?.let { "₹"+number(it) } ?: "—"),
            "Pickup" to (r.maxPickupKm?.let { number(it)+" km" } ?: "—"),
            "Trip" to tripLabel(r.minTripKm, r.maxTripKm))
    }
    private fun ride(parent: LinearLayout, data: org.json.JSONObject, full: Boolean) {
        val card = panel(parent)
        val line = row(card)
        val total = (data.getLong("base_paise") + data.getLong("bonus_paise")) / 100.0
        text(line, "₹"+number(total), 21, ink, true).expand()
        val sent = data.getString("status") == "dispatched"
        text(line, if (sent) "Dispatched" else "Failed", 12, if (sent) blue else 0xffab342f.toInt(), true).apply {
            background = shape(if (sent) pale else 0xffffeceb.toInt(), 14)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        text(card, number(data.getDouble("pickup_km"))+" km pickup · "+
            number(data.getDouble("trip_km"))+" km trip", 13, muted)
        if (full) {
            gap(card, 8)
            divider(card)
            gap(card, 7)
            val timing = row(card)
            text(timing, "Click latency", 13, muted).expand()
            val ms = if (data.isNull("latency_us")) "—" else
                "%.1f ms".format(java.util.Locale.US, data.getLong("latency_us") / 1000.0)
            text(timing, ms, 14, ink, true)
        }
    }
    private fun home() {
        text(page, "Home", 29, ink, true)
        text(page, "Rapido Captain", 14, muted)
        gap(page)
        val scan = panel(page, 0xffe5f5f0.toInt())
        scan.setPadding(dp(16), dp(20), dp(16), dp(24))
        val line = row(scan)
        line.addView(View(this).apply { background = shape(teal, 6) }, dp(12), dp(12))
        line.addView(View(this), dp(8), 1)
        status = text(line, "", 17, teal, true)
        gap(scan, 6)
        text(scan, "Matching offers are accepted automatically.", 14, ink)
        gap(scan, 18)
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
        heading("Ride rules", "Edit", "Ride rules")
        val summary = panel(page)
        summary.setPadding(dp(6), dp(16), dp(6), dp(16))
        val columns = row(summary)
        metrics().forEachIndexed { index, (label, value) ->
            if (index > 0) columns.addView(View(this).apply { setBackgroundColor(border) }, dp(1), dp(68))
            val cell = column()
            columns.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            cell.setPadding(dp(9), 0, dp(3), 0)
            text(cell, label, 13, muted)
            text(cell, value, 20, ink, true)
        }
        heading("Recent activity", "View all", "Activity")
        history(false)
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
        text(page, "Activity", 29, ink, true)
        text(page, "Your recent click history", 14, muted)
        gap(page, 16)
        val line = row(page)
        text(line, "All activity", 14, blue, true).apply {
            background = shape(pale, 14)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        link(line, "Refresh") { render() }
        gap(page)
        history(true)
        gap(page)
        text(page, "Dispatched means Android received the tap. Check Rapido for booking confirmation.", 13, muted)
    }
    private fun history(full: Boolean) {
        val list = column()
        page.addView(list)
        text(list, "Loading activity…", 14, muted)
        val currentPage = page
        Account.activity(this) { rows ->
            runOnUiThread {
                if (page !== currentPage) return@runOnUiThread
                list.removeAllViews()
                if (rows == null || rows.length() == 0) {
                    text(panel(list), if (rows == null) "Couldn’t load activity." else "No ride activity yet.", 14, muted)
                } else {
                    var day = ""
                    for (i in 0 until (if (full) rows.length() else 1)) {
                        val data = rows.getJSONObject(i)
                        if (full && data.has("recorded")) {
                            val time = data.optLong("recorded") * 1000L
                            val label = if (android.text.format.DateUtils.isToday(time)) "Today"
                                else android.text.format.DateFormat.getMediumDateFormat(this).format(java.util.Date(time))
                            if (day != label) {
                                text(list, label, 15, muted, true)
                                gap(list, 6)
                                day = label
                            }
                        }
                        ride(list, data, full)
                        gap(list)
                    }
                }
            }
        }
    }
    private fun settings() {
        text(page, "Settings", 29, ink, true)
        text(page, "Manage your preferences", 14, muted)
        gap(page, 18)
        text(page, "Ride rules · Rapido Captain", 18, ink, true)
        gap(page, 6)
        val rules = panel(page)
        rules.setPadding(dp(16), dp(4), dp(16), dp(4))
        val limits = metrics().take(2) + listOf(
            "Minimum trip" to (Config.rules.minTripKm?.let { number(it)+" km" } ?: "Any"),
            "Maximum trip" to (Config.rules.maxTripKm?.let { number(it)+" km" } ?: "Any"))
        limits.forEachIndexed { i, (label, value) ->
            if (i > 0) divider(rules)
            val line = row(rules)
            line.minimumHeight = dp(52)
            text(line, if (i == 1) "Maximum pickup" else label, 15, ink, true).expand()
            text(line, value, 15, blue, true)
            line.setOnClickListener { section = "Ride rules"; render() }
        }
        gap(page, 18)
        text(page, "Account", 18, ink, true)
        gap(page, 6)
        val account = panel(page)
        val profile = row(account)
        text(profile, "A", 14, blue, true).apply {
            background = shape(pale, 16)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        }
        profile.addView(View(this), dp(10), 1)
        val details = column()
        profile.addView(details)
        text(details, "Signed in", 16, ink, true)
        text(details, if (Account.active()) "Access active" else "Access inactive", 13, teal)
        link(account, "Refresh access") {
            Account.refresh(this, true) { result -> runOnUiThread { Toast.makeText(this, result, Toast.LENGTH_SHORT).show(); render() } }
        }
        gap(page)
        text(page, "Diagnostics", 18, ink, true)
        gap(page, 6)
        val diagnostics = panel(page)
        toggle(diagnostics, "Detailed logs", Config.verbose) { Config.setVerbose(this, it); render() }
        if (Config.verbose) {
            link(diagnostics, "Copy diagnostic logs") {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FastAccept logs", LogStore.dump()))
            }
            link(diagnostics, "Clear local statistics") { LogStore.clear() }
        }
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
            typeface = regular
            textSize = 15f
            isChecked = checked
            setOnCheckedChangeListener { _, value -> change(value) }
        })
    }
    private fun tripLabel(low: Double?, high: Double?) = when {
        low != null && high != null -> number(low)+"–"+number(high)+" km"
        high != null -> "≤ "+number(high)+" km"
        low != null -> number(low)+"+ km"
        else -> "Any distance"
    }

    private fun choices(parent: LinearLayout, labels: List<String>, choose: (Int) -> Unit): (Int) -> Unit {
        val strip = row(parent)
        val chips = labels.mapIndexed { index, label ->
            val box = column()
            strip.addView(box, LinearLayout.LayoutParams(0, -2, 1f))
            box.setPadding(dp(3), dp(6), dp(3), dp(6))
            box.minimumHeight = dp(48)
            box.setOnClickListener { choose(index) }
            text(box, label, 14, ink, true).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(36)
            }
        }
        return { active ->
            chips.forEachIndexed { i, chip ->
                val selected = i == active
                (chip.parent as View).isSelected = selected
                chip.setTextColor(if (selected) blue else ink)
                chip.background = shape(if (selected) pale else bg, 18, if (selected) blue else border)
            }
        }
    }

    private fun distanceEditor(title: String, values: List<Pair<String, Double?>>, applyValues: (List<Double?>) -> Unit) {
        val body = column()
        body.setPadding(dp(22), dp(16), dp(22), dp(8))
        val range = values.size == 2
        val inputs = values.map { (label, value) ->
            val input = field(body, label+" (km)", value?.let { number(it) }.orEmpty(),
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            if (range) input.hint = "No limit"
            gap(body)
            input.setSelectAllOnFocus(true)
            input
        }
        val dialog = android.app.AlertDialog.Builder(this).setTitle(title).setView(body)
            .setNegativeButton("Cancel", null).setPositiveButton("Apply", null).show()
        dialog.getButton(-1).setOnClickListener {
            val parsed = inputs.map { input ->
                val raw = input.text.toString().trim().replace(',', '.')
                val n = raw.toDoubleOrNull()
                if (raw.isBlank() && range) null
                else if (n == null || !n.isFinite() || n < 0 || n > Float.MAX_VALUE) {
                    input.error = "Enter a valid distance"
                    input.requestFocus()
                    return@setOnClickListener
                } else n
            }
            if (range && (parsed[0] ?: 0.0) > (parsed[1] ?: Double.MAX_VALUE)) {
                inputs[1].error = "Maximum must be at least the minimum"
                inputs[1].requestFocus()
                return@setOnClickListener
            }
            applyValues(parsed)
            dialog.dismiss()
        }
    }

    private fun rules() {
        val r = Config.rules
        val title = row(page)
        text(title, "Ride rules", 29, ink, true).expand()
        link(title, "Cancel") { section = "Home"; render() }
        text(page, "Rapido Captain · Tap a value to enter it exactly", 14, muted)
        gap(page)
        fun card() = panel(page).apply { setPadding(dp(12), dp(6), dp(12), dp(6)) }
        fun header(card: LinearLayout, label: String): LinearLayout {
            val line = row(card)
            text(line, label, 17, ink, true).expand()
            line.minimumHeight = dp(48)
            return line
        }
        val pricing = card()
        val fareLine = header(pricing, "Minimum fare")
        val fare = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine()
            gravity = Gravity.CENTER
            typeface = heavy
            textSize = 17f
            setTextColor(blue)
            background = shape(bg, 10, border)
            hint = "Enter"
            contentDescription = "Minimum fare in rupees"
            setText(r.minFare?.let { number(it) }.orEmpty())
            setSelectAllOnFocus(true)
            setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
        }
        text(fareLine, "₹ ", 18, blue, true)
        fareLine.addView(fare, dp(88), dp(48))
        val amounts = listOf(50, 100, 150, 200)
        val markFare = choices(pricing, amounts.map { "₹"+it }) { fare.setText(amounts[it].toString()) }
        fun amount() = fare.text.toString().replace(',', '.').toDoubleOrNull()
        fun refreshFare() = markFare(amounts.indexOfFirst { it.toDouble() == amount() })
        fare.doAfterTextChanged { refreshFare() }
        refreshFare()
        divider(pricing)
        val bonus = Switch(this).apply {
            text = "Include bonus in fare"
            typeface = regular
            textSize = 15f
            setTextColor(ink)
            isChecked = r.fareMode == FareMode.TOTAL
            minimumHeight = dp(48)
        }
        pricing.addView(bonus, LinearLayout.LayoutParams(-1, -2))

        val sliderTheme = android.view.ContextThemeWrapper(this, R.style.RulesTheme)
        fun style(slider: View, card: LinearLayout, label: String) {
            slider.contentDescription = label
            card.addView(slider, LinearLayout.LayoutParams(-1, dp(48)))
        }
        fun scale(card: LinearLayout): TextView {
            val line = row(card)
            text(line, "0 km", 12, muted).expand()
            return text(line, "", 12, muted)
        }
        fun valueButton(line: LinearLayout) = text(line, "", 16, blue, true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            minimumWidth = dp(70)
        }
        gap(page)
        val pickup = card()
        val pickupText = valueButton(header(pickup, "Maximum pickup"))
        val single = Slider(sliderTheme)
        style(single, pickup, "Maximum pickup in kilometres")
        val pickupEnd = scale(pickup)
        var cap = r.maxPickupKm
        val caps = listOf(0.5, 1.0, 2.0, 5.0)
        lateinit var updatePickup: (Double) -> Unit
        val markPickup = choices(pickup, caps.map { number(it)+" km" }) { updatePickup(caps[it]) }
        fun showPickup() {
            pickupText.text = cap?.let { number(it)+" km" } ?: "Set limit"
            markPickup(caps.indexOf(cap))
        }
        updatePickup = { value ->
            cap = value
            single.valueTo = maxOf(20f, value.toFloat())
            single.value = value.toFloat()
            pickupEnd.text = number(single.valueTo.toDouble())+" km"
            showPickup()
        }
        updatePickup(cap ?: 0.0)
        if (r.maxPickupKm == null) { cap = null; showPickup() }
        single.addOnChangeListener { _, value, user ->
            if (user) { cap = kotlin.math.round(value.toDouble()*10)/10; showPickup() }
        }
        pickupText.setOnClickListener {
            distanceEditor("Maximum pickup", listOf("Distance" to cap)) { updatePickup(it.first()!!) }
        }

        gap(page)
        val trip = card()
        val tripText = valueButton(header(trip, "Trip distance"))
        val range = RangeSlider(sliderTheme)
        style(range, trip, "Trip distance in kilometres")
        val tripEnd = scale(trip)
        var low = r.minTripKm
        var high = r.maxTripKm
        val bands = listOf(null to null, null to 5.0, 5.0 to 15.0, 15.0 to null)
        lateinit var updateTrip: (Double?, Double?) -> Unit
        val markTrip = choices(trip, listOf("Any", "Short", "Medium", "Long")) {
            updateTrip(bands[it].first, bands[it].second)
        }
        fun showTrip() {
            tripText.text = tripLabel(low, high)
            markTrip(bands.indexOf(low to high))
        }
        updateTrip = { a, b ->
            low = a
            high = b
            range.valueTo = maxOf(50f, a?.toFloat() ?: 0f, b?.toFloat() ?: 0f)
            range.values = listOf(a?.toFloat() ?: 0f, b?.toFloat() ?: range.valueTo)
            tripEnd.text = number(range.valueTo.toDouble())+" km"
            showTrip()
        }
        updateTrip(low, high)
        range.addOnChangeListener { slider, moved, user ->
            if (user) {
                val v = slider.values
                val lower = kotlin.math.round(v.first().toDouble()*10)/10
                val upper = kotlin.math.round(v.last().toDouble()*10)/10
                if (moved == v.first()) low = lower.takeIf { it > 0 }
                if (moved == v.last()) high = upper
                showTrip()
            }
        }
        tripText.setOnClickListener {
            distanceEditor("Trip distance", listOf("Minimum" to low, "Maximum" to high)) { updateTrip(it[0], it[1]) }
        }
        gap(page, 16)
        button(page, if (Config.enabled) "Save rules and pause" else "Save rules") {
            val rules = RideRules(minFare = amount(), maxPickupKm = cap, minTripKm = low, maxTripKm = high,
                fareMode = if (bonus.isChecked) FareMode.TOTAL else FareMode.BASE)
            when {
                rules.minFare?.let { it.isFinite() && it > 0 } != true -> {
                    fare.requestFocus()
                    fare.error = "Enter a fare above ₹0"
                }
                cap == null -> pickupText.performClick()
                !rules.valid() -> tripText.performClick()
                Config.saveRules(this, rules) -> { section = "Home"; render() }
            }
        }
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
