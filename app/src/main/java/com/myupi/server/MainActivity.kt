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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var checkerWebView: WebView
    private lateinit var terminalText: TextView
    private lateinit var terminalScroll: ScrollView
    private lateinit var workerInput: EditText
    private lateinit var secretInput: EditText
    private lateinit var upiInput: EditText
    private lateinit var midInput: EditText

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var isRunning = false
    @Volatile private var checkingOrder = false
    private var currentOrderId: String? = null
    private var orderIndex = 0
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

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

        // লাইভ স্ক্রলযোগ্য টার্মিনাল
        terminalText = TextView(this).apply {
            text = "[READY] Terminal active. Tap START to begin.\n"
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#34D399"))
            setPadding(14, 12, 14, 12)
        }
        terminalScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 340)
            setBackgroundColor(Color.parseColor("#0B1120"))
            addView(terminalText)
        }

        // হিডেন WebView (Zero-CORS Paytm Status Checker)
        checkerWebView = WebView(this).apply {
            visibility = View.GONE
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    val oid = currentOrderId ?: return
                    view?.evaluateJavascript("(function(){ return document.body ? document.body.innerText : ''; })();") { raw ->
                        val cleaned = unescapeJsString(raw ?: "")
                        handlePaytmResponse(oid, cleaned)
                    }
                }
            }
        }

        // Paytm Business Login WebView
        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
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
                checkingOrder = false
                log("SERVER STARTED (Checking every 3s)")
                pollLoop()
            }
        }

        stopBtn.setOnClickListener {
            isRunning = false
            checkingOrder = false
            stopService(Intent(this, BridgeService::class.java))
            log("SERVER STOPPED.")
        }

        root.addView(workerInput)
        root.addView(secretInput)
        root.addView(upiInput)
        root.addView(midInput)
        root.addView(btnRow)
        root.addView(terminalScroll)
        root.addView(checkerWebView)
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
        val mid = midInput.text.toString().trim()

        if (wUrl.isNotEmpty() && mid.isNotEmpty() && !checkingOrder) {
            thread {
                try {
                    val conn = URL("$wUrl/api/bridge/pending").openConnection() as HttpURLConnection
                    conn.setRequestProperty("x-proxy-secret", sec)
                    conn.connectTimeout = 6000
                    conn.readTimeout = 6000
                    val resp = conn.inputStream.bufferedReader().readText()
                    val orders = JSONObject(resp).optJSONArray("orders")

                    if (orders != null && orders.length() > 0) {
                        val idx = orderIndex % orders.length()
                        orderIndex++
                        val orderId = orders.getJSONObject(idx).getString("id")
                        checkingOrder = true
                        currentOrderId = orderId
                        log("Checking $orderId (${idx + 1}/${orders.length()})...")
                        runOnUiThread { loadPaytmStatusUrl(mid, orderId) }
                    }
                } catch (e: Exception) {
                    log("Worker poll err: ${e.message}")
                }
            }
        }
        handler.postDelayed({ pollLoop() }, 3000)
    }

    private fun loadPaytmStatusUrl(mid: String, orderId: String) {
        val payload = """{"MID":"$mid","ORDERID":"$orderId"}"""
        val url = "https://securegw.paytm.in/merchant-status/getTxnStatus?JsonData=" + URLEncoder.encode(payload, "UTF-8")
        checkerWebView.loadUrl(url)
    }

    private fun handlePaytmResponse(orderId: String, body: String) {
        checkingOrder = false
        currentOrderId = null
        if (body.isBlank()) {
            log("Empty response for $orderId")
            return
        }
        try {
            val data = JSONObject(body)
            val status = data.optString("STATUS", "UNKNOWN")
            val msg = data.optString("RESPMSG", "")
            log("Paytm [$orderId] -> $status ($msg)")
            if (status == "TXN_SUCCESS") {
                val utr = data.optString("BANKTXNID", data.optString("TXNID", "PAYTM-" + System.currentTimeMillis()))
                confirmOrderOnWorker(orderId, utr)
            }
        } catch (e: Exception) {
            val shortBody = body.replace("\n", " ").take(120)
            log("Non-JSON [$orderId]: $shortBody")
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
                log("PAID CONFIRMED! $orderId | UTR: $utr (HTTP $code)")
            } catch (e: Exception) {
                log("Confirm err: ${e.message}")
            }
        }
    }
}