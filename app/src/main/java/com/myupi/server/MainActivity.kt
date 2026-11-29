package com.myupi.server

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.*
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var terminalText: TextView
    private lateinit var terminalScroll: ScrollView
    private lateinit var workerInput: EditText
    private lateinit var secretInput: EditText
    private lateinit var upiInput: EditText
    private lateinit var midInput: EditText

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var isRunning = false
    @Volatile private var pendingOrders: JSONArray = JSONArray()
    private val confirmedOrderIds = Collections.synchronizedSet(mutableSetOf<String>())
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private var lastReloadTime = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val prefs = getSharedPreferences("upi_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 32, 20, 20)
        }

        workerInput = EditText(this).apply {
            hint = "Worker URL (https://xxx.workers.dev)"
            textSize = 13f
            setText(prefs.getString("worker_url", ""))
        }
        secretInput = EditText(this).apply {
            hint = "Secret Key"
            textSize = 13f
            setText(prefs.getString("secret_key", "MY_SUPER_SECRET_123"))
        }
        upiInput = EditText(this).apply {
            hint = "Paytm UPI ID (paytm...@pty)"
            textSize = 13f
            setText(prefs.getString("upi_id", ""))
        }
        midInput = EditText(this).apply {
            hint = "Paytm MID"
            textSize = 13f
            setText(prefs.getString("paytm_mid", ""))
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startBtn = Button(this).apply { text = "START"; textSize = 12f }
        val stopBtn = Button(this).apply { text = "STOP"; textSize = 12f }
        val syncBtn = Button(this).apply { text = "SYNC"; textSize = 12f }
        val clearBtn = Button(this).apply { text = "CLEAR"; textSize = 12f }
        btnRow.addView(startBtn)
        btnRow.addView(stopBtn)
        btnRow.addView(syncBtn)
        btnRow.addView(clearBtn)

        terminalText = TextView(this).apply {
            text = "[READY] আগে নিচে Paytm Business-এ লগইন করে Payments পেজ ওপেন করুন, তারপর START চাপুন।\n"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#34D399"))
            setPadding(14, 12, 14, 12)
        }
        terminalScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 300)
            setBackgroundColor(Color.parseColor("#0B1120"))
            addView(terminalText)
        }

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (isRunning && pendingOrders.length() > 0) {
                        handler.postDelayed({ scanDashboardForPayments() }, 2500)
                    }
                }
            }
            loadUrl("https://business.paytm.com/")
        }

        clearBtn.setOnClickListener {
            terminalText.text = ""
            log("Terminal cleared.")
        }

        syncBtn.setOnClickListener {
            savePrefs(prefs)
            val wUrl = workerInput.text.toString().trim().trimEnd('/')
            val sec = secretInput.text.toString().trim()
            val upi = upiInput.text.toString().trim()
            val mid = midInput.text.toString().trim()
            log("Syncing merchant to Worker...")

            thread {
                try {
                    val conn = URL("$wUrl/api/bridge/sync-merchant").openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("x-proxy-secret", sec)
                    conn.doOutput = true
                    conn.outputStream.write(
                        JSONObject()
                            .put("provider", "paytm")
                            .put("upiId", upi)
                            .put("merchantId", mid)
                            .toString()
                            .toByteArray()
                    )
                    val code = conn.responseCode
                    log(if (code == 200) "SYNC OK (HTTP 200)" else "SYNC FAILED (HTTP $code)")
                } catch (e: Exception) {
                    log("SYNC ERROR: ${e.message}")
                }
            }
        }

        startBtn.setOnClickListener {
            savePrefs(prefs)
            val intent = Intent(this, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            if (!isRunning) {
                isRunning = true
                lastReloadTime = 0L
                log("SERVER STARTED (Safe Mode: 5s scan / 20s refresh)")
                pollLoop()
            }
        }

        stopBtn.setOnClickListener {
            isRunning = false
            stopService(Intent(this, BridgeService::class.java))
            log("SERVER STOPPED.")
        }

        root.addView(workerInput)
        root.addView(secretInput)
        root.addView(upiInput)
        root.addView(midInput)
        root.addView(btnRow)
        root.addView(terminalScroll)
        root.addView(webView)
        setContentView(root)
    }

    private fun log(msg: String) {
        val ts = timeFmt.format(Date())
        runOnUiThread {
            terminalText.append("[$ts] $msg\n")
            if (terminalText.lineCount > 120) {
                val txt = terminalText.text.toString()
                terminalText.text = txt.substring(txt.length / 2)
            }
            terminalScroll.post { terminalScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun savePrefs(prefs: android.content.SharedPreferences) {
        prefs.edit()
            .putString("worker_url", workerInput.text.toString().trim().trimEnd('/'))
            .putString("secret_key", secretInput.text.toString().trim())
            .putString("upi_id", upiInput.text.toString().trim())
            .putString("paytm_mid", midInput.text.toString().trim())
            .apply()
    }

    private fun pollLoop() {
        if (!isRunning) return
        val wUrl = workerInput.text.toString().trim().trimEnd('/')
        val sec = secretInput.text.toString().trim()

        if (wUrl.isNotEmpty()) {
            thread {
                try {
                    val conn = URL("$wUrl/api/bridge/pending").openConnection() as HttpURLConnection
                    conn.setRequestProperty("x-proxy-secret", sec)
                    conn.connectTimeout = 6000
                    conn.readTimeout = 6000
                    val resp = conn.inputStream.bufferedReader().readText()
                    val orders = JSONObject(resp).optJSONArray("orders") ?: JSONArray()
                    pendingOrders = orders

                    if (orders.length() > 0) {
                        val now = System.currentTimeMillis()
                        if (now - lastReloadTime >= 20000L) {
                            lastReloadTime = now
                            log("Pending: ${orders.length()} -> Safe Refresh (20s cooldown)...")
                            runOnUiThread { webView.reload() }
                        } else {
                            runOnUiThread { scanDashboardForPayments() }
                        }
                    }
                } catch (e: Exception) {
                    log("Worker poll err: ${e.message}")
                }
            }
        }
        handler.postDelayed({ pollLoop() }, 5000)
    }

    private fun scanDashboardForPayments() {
        if (!isRunning || pendingOrders.length() == 0) return
        webView.evaluateJavascript("(function(){ return document.body ? document.body.innerText : ''; })();") { raw ->
            val pageText = unescapeJsString(raw ?: "")
            val normText = pageText.replace('\u00A0', ' ').replace(Regex("\\s+"), " ")

            if (normText.contains("Sign in", ignoreCase = true) && !normText.contains("Payment", ignoreCase = true)) {
                log("⚠️ Paytm Business লগইন করা নেই! নিচে লগইন করুন।")
                return@evaluateJavascript
            }

            for (i in 0 until pendingOrders.length()) {
                val ord = pendingOrders.getJSONObject(i)
                val orderId = ord.getString("id")
                if (confirmedOrderIds.contains(orderId)) continue

                val amt = ord.getDouble("amount")
                val amtDec = String.format(Locale.US, "%.2f", amt)

                val amtRegex = if (amt % 1.0 == 0.0) {
                    Regex("₹\\s*${amt.toInt()}(\\.00)?(?!\\d)")
                } else {
                    val decTrim = amtDec.trimEnd('0')
                    Regex("₹\\s*(${Regex.escape(amtDec)}|${Regex.escape(decTrim)})(?!\\d)")
                }

                val matched = normText.contains(orderId, ignoreCase = true) || amtRegex.containsMatchIn(normText)

                if (matched) {
                    confirmedOrderIds.add(orderId)
                    val utr = "PTM-" + System.currentTimeMillis()
                    log("✅ MATCH FOUND for $orderId (₹$amtDec)!")
                    confirmOrderOnWorker(orderId, utr)
                    break
                } else {
                    val seen = Regex("₹\\s*[0-9.,]+").findAll(normText).map { it.value }.take(4).joinToString(", ")
                    log("⏳ Waiting $orderId (₹$amtDec) | Page has: [$seen]")
                }
            }
        }
    }

    private fun unescapeJsString(raw: String): String {
        return try {
            JSONObject("{\"v\":$raw}").getString("v")
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    private fun confirmOrderOnWorker(orderId: String, utr: String) {
        val wUrl = workerInput.text.toString().trim().trimEnd('/')
        val sec = secretInput.text.toString().trim()
        thread {
            try {
                val conn = URL("$wUrl/api/bridge/confirm").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("x-proxy-secret", sec)
                conn.outputStream.write(
                    JSONObject().put("orderId", orderId).put("utr", utr).toString().toByteArray()
                )
                val code = conn.responseCode
                if (code == 200) {
                    log("🎉 PAID CONFIRMED! $orderId (HTTP 200)")
                } else {
                    confirmedOrderIds.remove(orderId)
                    log("❌ Confirm failed: HTTP $code")
                }
            } catch (e: Exception) {
                confirmedOrderIds.remove(orderId)
                log("Confirm err: ${e.message}")
            }
        }
    }
}