package com.myupi.server

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.*
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var logText: TextView
    private lateinit var workerInput: EditText
    private lateinit var secretInput: EditText
    private lateinit var upiInput: EditText
    private lateinit var midInput: EditText

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var isRunning = false
    private var checkingOrder = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val prefs = getSharedPreferences("upi_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 36, 24, 24)
        }

        workerInput = EditText(this).apply {
            hint = "Worker URL (https://xxx.workers.dev)"
            setText(prefs.getString("worker_url", ""))
        }
        secretInput = EditText(this).apply {
            hint = "Secret Key (MY_SUPER_SECRET_123)"
            setText(prefs.getString("secret_key", "MY_SUPER_SECRET_123"))
        }
        upiInput = EditText(this).apply {
            hint = "Paytm UPI ID (paytmqr...@paytm)"
            setText(prefs.getString("upi_id", ""))
        }
        midInput = EditText(this).apply {
            hint = "Paytm MID (Auto-detect or enter manually)"
            setText(prefs.getString("paytm_mid", ""))
        }

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startBtn = Button(this).apply { text = "START 24/7" }
        val stopBtn = Button(this).apply { text = "STOP" }
        val syncBtn = Button(this).apply { text = "SYNC" }
        btnRow.addView(startBtn)
        btnRow.addView(stopBtn)
        btnRow.addView(syncBtn)

        logText = TextView(this).apply {
            text = "Step 1: Log in to Paytm Business below -> MID will auto-detect."
            textSize = 12f
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.parseColor("#111827"))
            setTextColor(Color.parseColor("#34D399"))
        }

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(object {
                @JavascriptInterface
                fun onMidDetected(mid: String) {
                    runOnUiThread {
                        if (mid.length >= 15) {
                            midInput.setText(mid)
                            prefs.edit().putString("paytm_mid", mid).apply()
                            logText.text = "Paytm MID Auto-Detected: $mid\nNow tap SYNC and START 24/7."
                        }
                    }
                }

                @JavascriptInterface
                fun onPaytmResult(orderId: String, jsonStr: String) {
                    checkingOrder = false
                    try {
                        val data = JSONObject(jsonStr)
                        val status = data.optString("STATUS")
                        if (status == "TXN_SUCCESS") {
                            val utr = data.optString("BANKTXNID", data.optString("TXNID", "PAYTM-" + System.currentTimeMillis()))
                            confirmOrderOnWorker(orderId, utr)
                        } else {
                            runOnUiThread { logText.text = "Waiting $orderId: ${data.optString("RESPMSG", "Pending...")}" }
                        }
                    } catch (e: Exception) {
                        runOnUiThread { logText.text = "Check error: ${e.message}" }
                    }
                }
            }, "AndroidBridge")

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    val js = """
                        (function() {
                            const txt = JSON.stringify(localStorage) + ' ' + document.cookie;
                            const m = txt.match(/"mid"\s*:\s*"([A-Za-z0-9]{15,25})"/i);
                            if (m && m[1]) AndroidBridge.onMidDetected(m[1]);
                        })();
                    """.trimIndent()
                    view?.evaluateJavascript(js, null)
                }
            }
            loadUrl("https://business.paytm.com/")
        }

        syncBtn.setOnClickListener {
            savePrefs(prefs)
            val wUrl = workerInput.text.toString().trim().trimEnd('/')
            val sec = secretInput.text.toString().trim()
            val upi = upiInput.text.toString().trim()
            val mid = midInput.text.toString().trim()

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
                    runOnUiThread {
                        logText.text = if (code == 200) "Synced with Worker successfully!" else "Sync Failed: HTTP $code"
                    }
                } catch (e: Exception) {
                    runOnUiThread { logText.text = "Sync Error: ${e.message}" }
                }
            }
        }

        startBtn.setOnClickListener {
            savePrefs(prefs)
            val intent = Intent(this, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            if (!isRunning) {
                isRunning = true
                logText.text = "Paytm 24/7 Server Started (WebView Mode)"
                pollLoop()
            }
        }

        stopBtn.setOnClickListener {
            isRunning = false
            stopService(Intent(this, BridgeService::class.java))
            logText.text = "Server Stopped."
        }

        root.addView(workerInput)
        root.addView(secretInput)
        root.addView(upiInput)
        root.addView(midInput)
        root.addView(btnRow)
        root.addView(logText)
        root.addView(webView)
        setContentView(root)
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
                        val orderId = orders.getJSONObject(0).getString("id")
                        checkingOrder = true
                        runOnUiThread { checkPaytmInsideWebView(mid, orderId) }
                    }
                } catch (_: Exception) { }
            }
        }
        handler.postDelayed({ pollLoop() }, 3000)
    }

    private fun checkPaytmInsideWebView(mid: String, orderId: String) {
        val payload = """{"MID":"$mid","ORDERID":"$orderId"}"""
        val js = """
            fetch('https://securegw.paytm.in/merchant-status/getTxnStatus?JsonData=' + encodeURIComponent('$payload'), {
                credentials: 'include'
            })
            .then(r => r.text())
            .then(t => AndroidBridge.onPaytmResult('$orderId', t))
            .catch(e => AndroidBridge.onPaytmResult('$orderId', JSON.stringify({STATUS:'ERR', RESPMSG: e.toString()})));
        """.trimIndent()
        webView.evaluateJavascript(js, null)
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
                conn.responseCode
                runOnUiThread { logText.text = "PAID! Order: $orderId | UTR: $utr" }
            } catch (_: Exception) { }
        }
    }
}
