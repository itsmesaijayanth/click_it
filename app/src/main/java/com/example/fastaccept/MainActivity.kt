package com.example.fastaccept

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.widget.*

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var logs: TextView
    private lateinit var runButton: Button
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            val service = if (FastAcceptService.instance != null) "connected" else "OFF"
            status.text = "Service: $service  |  ${if (Config.enabled) "RUNNING" else "PAUSED"}  |  " +
                if (Config.preview) "Preview" else "Live clicks"
            status.append("\n" + LogStore.summary())
            runButton.text = if (Config.enabled) "Pause scanning" else "Start scanning"
            val latest = LogStore.recent()
            if (logs.text.toString() != latest) logs.text = latest
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.load(this)
        Account.load(this)
        fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }
        fun label(value: String, size: Float = 14f, bold: Boolean = false) = TextView(this).apply {
            text = value
            textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }.also { box.addView(it) }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            setOnClickListener { action() }
        }.also { box.addView(it) }
        fun field(title: String, value: String?, numeric: Boolean = true): EditText {
            label(title)
            return EditText(this).apply {
                setSingleLine()
                inputType = if (numeric) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                setText(value.orEmpty())
            }.also { box.addView(it) }
        }
        fun toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) =
            Switch(this).apply {
                text = title
                isChecked = checked
                setOnCheckedChangeListener { _, value -> change(value) }
            }.also { box.addView(it) }

        label("FastAccept v3.1", 24f, true)
        val server = field("Account server HTTPS URL", Account.endpoint(this), false)
        val email = field("Email", "", false)
        val password = field("Password", "", false).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val accountStatus = label(if (Account.active()) "Access active" else "Sign in to check access")
        fun signIn(register: Boolean) {
            Account.login(this, server.text.toString(), email.text.toString(), password.text.toString(), register) { result ->
                runOnUiThread {
                    password.text.clear()
                    accountStatus.text = result
                    Account.refresh(this, true) { runOnUiThread { accountStatus.text = it } }
                }
            }
        }
        button("Sign in") { signIn(false) }
        button("Register") { signIn(true) }
        button("Refresh access") {
            Account.refresh(this, true) { runOnUiThread { accountStatus.text = it } }
        }
        button("Sign out") {
            Config.setEnabled(this, false)
            Account.logout(this)
            accountStatus.text = "Signed out"
        }
        status = label("")
        button("Open Accessibility Settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        label("Ride rules", 18f, true)
        val rules = Config.rules
        val pkg = field("Target package", rules.packageName, false)
        val minFare = field("Minimum fare (₹)", rules.minFare?.toString())
        label("Fare includes bonus or base only")
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Total including bonus", "Base fare only"))
            setSelection(if (rules.fareMode == FareMode.BASE) 1 else 0)
        }.also { box.addView(it) }
        val pickup = field("Maximum pickup distance (km)", rules.maxPickupKm?.toString())
        val minTrip = field("Minimum trip distance (km), optional", rules.minTripKm?.toString())
        val maxTrip = field("Maximum trip distance (km), optional", rules.maxTripKm?.toString())
        button("Save rules and pause") {
            fun optional(field: EditText): Double? {
                val value = field.text.toString().trim()
                if (value.isEmpty()) return null
                return value.toDoubleOrNull() ?: Double.NaN
            }
            val value = RideRules(pkg.text.toString().trim(), optional(minFare), optional(pickup),
                optional(minTrip), optional(maxTrip), if (mode.selectedItemPosition == 1) FareMode.BASE else FareMode.TOTAL)
            val ok = Config.saveRules(this, value)
            Toast.makeText(this, if (ok) "Rules saved. Scanning paused." else
                "Enter a valid package, fare and distances. Minimum cannot exceed maximum.", Toast.LENGTH_LONG).show()
        }
        label("Among matching cards, the highest fare wins, then the nearest pickup and shortest trip.")
        toggle("Preview only (no taps)", Config.preview) { Config.setPreview(this, it) }
        runButton = button("Start scanning") {
            if (!Config.enabled && FastAcceptService.instance == null) {
                Toast.makeText(this, "Enable FastAccept in Accessibility Settings first", Toast.LENGTH_LONG).show()
            } else if (!Config.enabled && !Account.active()) {
                Toast.makeText(this, "Sign in with active access first", Toast.LENGTH_LONG).show()
            } else if (!Config.setEnabled(this, !Config.enabled)) {
                Toast.makeText(this, "Save valid ride rules first", Toast.LENGTH_LONG).show()
            }
        }
        label("Diagnostics", 18f, true)
        toggle("Detailed card decisions", Config.verbose) { Config.setVerbose(this, it) }
        button("Copy Logs") {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("FastAccept v2 logs", LogStore.dump()))
        }
        button("Clear Logs and Statistics") { LogStore.clear() }
        logs = label("", 11f)
        setContentView(ScrollView(this).apply { addView(box) })
    }

    override fun onResume() { super.onResume(); Account.refresh(this, true); handler.removeCallbacks(refresh); refresh.run() }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
}
