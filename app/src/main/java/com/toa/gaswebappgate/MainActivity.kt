package com.toa.gaswebappgate

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    companion object {
        private const val BASE = "https://appassets.androidplatform.net/"
        private const val BRIDGE = "AndroidGas"
        private val FN = Regex("^[A-Za-z_$][A-Za-z0-9_$]{0,127}$")
        private val HEAD = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
        private val HTML = Regex("<html(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
        private val DOCTYPE = Regex("<!doctype\\s[^>]+>", RegexOption.IGNORE_CASE)
    }

    private val client = GasClient()
    private lateinit var store: ConnectionStore
    private lateinit var toolbar: Toolbar
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var placeholder: TextView
    private val settingsWorker = Executors.newSingleThreadExecutor()
    private val rpcWorker = ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, ArrayBlockingQueue(64))
    private lateinit var bridgeSource: String
    private var connection: Connection? = null
    private var pageNonce = ""
    private var busy = false
    private var settingsDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ConnectionStore(this)
        bridgeSource = assets.open("gas-bridge.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        createUi()
        setupWebView()
        try {
            connection = store.load()
        } catch (_: Exception) {
            toast("保存された接続情報を復号できません。再設定してください。")
        }
        val saved = connection
        if (saved == null) {
            placeholder.text = "接続設定をして開始"
            showSettings()
        } else {
            val cached = store.readHtml(saved)
            if (cached != null) showHtml(cached) else refresh()
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun createUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        toolbar = Toolbar(this).apply {
            title = getString(R.string.app_name)
            setBackgroundColor(Color.rgb(20, 107, 103))
            setTitleTextColor(Color.WHITE)
            setPopupTheme(androidx.appcompat.R.style.ThemeOverlay_AppCompat_Light)
            menu.add(0, 1, 0, "画面HTMLを再取得").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            menu.add(0, 2, 1, "接続設定").setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            overflowIcon?.setTint(Color.WHITE)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> { refresh(); true }
                    2 -> { showSettings(); true }
                    else -> false
                }
            }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(48)))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        val frame = FrameLayout(this)
        web = WebView(this).apply { visibility = View.INVISIBLE }
        frame.addView(web, FrameLayout.LayoutParams(-1, -1))
        placeholder = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 15f
            text = "HTMLを読み込み中…"
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        frame.addView(placeholder, FrameLayout.LayoutParams(-1, -1))
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            safeBrowsingEnabled = true
        }
        WebView.setWebContentsDebuggingEnabled(false)
        web.addJavascriptInterface(GasBridge(), BRIDGE)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (request.isForMainFrame && uri.scheme in listOf("http", "https") && request.hasGesture()) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: ActivityNotFoundException) {
                        toast("リンクを開けるブラウザがありません。")
                    }
                }
                // Always block navigation inside this privileged WebView.
                return true
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // Protect the bridge from remote main-frame content (including navigation via POST).
                if (request.isForMainFrame && request.url.toString() != BASE) {
                    return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                        mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream("Navigation blocked".toByteArray()))
                }
                return null
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                showJsDialog(message, result, false)
                return true
            }
            override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                showJsDialog(message, result, true)
                return true
            }
        }
    }

    private fun showJsDialog(message: String, result: JsResult, confirm: Boolean) {
        if (isFinishing || isDestroyed) {
            result.cancel()
            return
        }
        var resolved = false
        fun finish(accepted: Boolean) {
            if (resolved) return
            resolved = true
            if (accepted) result.confirm() else result.cancel()
        }
        val builder = AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("OK") { _, _ -> finish(true) }
        if (confirm) builder.setNegativeButton("キャンセル") { _, _ -> finish(false) }
        val dialog = builder.create()
        dialog.setOnCancelListener { finish(false) }
        dialog.setOnDismissListener { finish(false) }
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
    }

    private fun showHtml(html: String) {
        pageNonce = UUID.randomUUID().toString()
        val script = bridgeSource.replace("__PAGE_NONCE__", pageNonce)
        // Disallow frames/objects and form navigations in a page with a native bridge.
        // External HTTPS scripts can still run: only load trusted GAS projects.
        val injection = """<meta http-equiv="Content-Security-Policy" content="frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"><script>$script</script>"""
        val head = HEAD.find(html)
        val injected = if (head != null) {
            html.substring(0, head.range.last + 1) + injection + html.substring(head.range.last + 1)
        } else {
            val start = HTML.find(html) ?: DOCTYPE.find(html)
            val index = start?.let { it.range.last + 1 } ?: 0
            html.substring(0, index) + "<head>$injection</head>" + html.substring(index)
        }
        placeholder.visibility = View.GONE
        web.visibility = View.VISIBLE
        web.stopLoading()
        web.loadDataWithBaseURL(BASE, injected, "text/html", "UTF-8", null)
    }

    private inner class GasBridge {
        @JavascriptInterface
        fun callGasFunction(reqId: String, fnName: String, jsonArgs: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed || pageNonce.isEmpty() ||
                    !reqId.startsWith("$pageNonce:") || reqId.length > 90) return@runOnUiThread
                val config = connection ?: return@runOnUiThread deliver(reqId, error("接続設定がありません。"))
                if (!FN.matches(fnName) || fnName.endsWith("_") || jsonArgs.length > 2_000_000) {
                    deliver(reqId, error("関数名または引数が不正です。"))
                    return@runOnUiThread
                }
                try {
                    rpcWorker.execute {
                        val response = try {
                            client.call(config, fnName, JSONArray(jsonArgs))
                        } catch (e: Exception) {
                            error(errorText(e))
                        }
                        runOnUiThread { deliver(reqId, response) }
                    }
                } catch (_: RejectedExecutionException) {
                    deliver(reqId, error("通信が混み合っています。少し待って再試行してください。"))
                }
            }
        }
    }

    private fun deliver(id: String, response: JSONObject) {
        if (isFinishing || isDestroyed || pageNonce.isEmpty() || !id.startsWith("$pageNonce:")) return
        val encoded = Base64.encodeToString(response.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        web.evaluateJavascript("window.__gasGateReceive && window.__gasGateReceive(${JSONObject.quote(id)},${JSONObject.quote(encoded)});", null)
    }

    private fun error(message: String): JSONObject = JSONObject().put("ok", false).put("error", message)
    private fun errorText(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException -> "通信がタイムアウトしました。"
        is java.net.UnknownHostException -> "インターネット接続を確認してください。"
        is javax.net.ssl.SSLException -> "安全なHTTPS接続を確立できませんでした。"
        else -> (e.message ?: "通信に失敗しました。").take(500)
    }

    private fun setBusy(value: Boolean) {
        busy = value
        progress.visibility = if (value) View.VISIBLE else View.GONE
        toolbar.menu.findItem(1).isEnabled = !value
        toolbar.menu.findItem(2).isEnabled = !value
    }

    private fun refresh() {
        if (busy) return
        val saved = connection ?: run { showSettings(); return }
        setBusy(true)
        settingsWorker.execute {
            val result = runCatching {
                client.getHtml(saved).also { store.writeHtml(saved, it) }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setBusy(false)
                result.onSuccess {
                    showHtml(it)
                    toast("画面HTMLを更新しました。")
                }.onFailure {
                    val message = errorText(it as? Exception ?: Exception("通信エラー"))
                    if (web.visibility != View.VISIBLE) placeholder.text = "HTMLを取得できませんでした。右上メニューから再試行してください。"
                    toast(message)
                }
            }
        }
    }

    private fun showSettings() {
        if (busy || settingsDialog?.isShowing == true) return
        val old = connection
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        fun label(text: String) = TextView(this).apply { this.text = text }
        val urlField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            hint = "https://script.google.com/macros/s/…/exec"
            setText(old?.url.orEmpty())
        }
        val secretField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            hint = "シークレットキー"
            setText(old?.secret.orEmpty())
        }
        val status = TextView(this).apply {
            setPadding(0, dp(12), 0, 0)
            text = "通信テストが成功した場合のみ保存します。"
        }
        fields.addView(label("GAS WebアプリURL"))
        fields.addView(urlField)
        fields.addView(label("シークレットキー").apply { setPadding(0, dp(16), 0, 0) })
        fields.addView(secretField)
        fields.addView(status)
        val scroll = ScrollView(this).apply { addView(fields) }
        val dialog = AlertDialog.Builder(this).setTitle("接続設定")
            .setView(scroll)
            .setPositiveButton("接続して保存", null)
            .setNegativeButton("キャンセル", null).create()
        settingsDialog = dialog
        dialog.setOnDismissListener { settingsDialog = null }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = try { GasClient.validateUrl(urlField.text.toString()) }
                catch (e: Exception) { urlField.error = e.message; return@setOnClickListener }
            val secret = secretField.text.toString()
            if (secret.isBlank() || secret.length > 16384) {
                secretField.error = "有効なキーを入力してください。"
                return@setOnClickListener
            }
            val same = old != null && old.url == url && old.secret == secret
            val next = Connection(url, secret, if (same) old!!.cacheId else UUID.randomUUID().toString())
            setBusy(true)
            status.text = "GASに接続しています…"
            urlField.isEnabled = false
            secretField.isEnabled = false
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            dialog.setCancelable(false)
            dialog.setCanceledOnTouchOutside(false)
            settingsWorker.execute {
                val result = runCatching {
                    client.getHtml(next).also { store.save(next, it) }
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setBusy(false)
                    result.onSuccess {
                        // Invalidate outstanding JS callbacks before switching configuration.
                        pageNonce = ""
                        if (!same) {
                            web.stopLoading()
                            WebStorage.getInstance().deleteAllData()
                            web.clearCache(true)
                        }
                        connection = next
                        dialog.dismiss()
                        showHtml(it)
                        toast("接続設定を保存しました。")
                    }.onFailure {
                        status.text = errorText(it as? Exception ?: Exception("接続エラー"))
                        urlField.isEnabled = true
                        secretField.isEnabled = true
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                        dialog.setCancelable(true)
                        dialog.setCanceledOnTouchOutside(true)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        pageNonce = ""
        client.cancelAll()
        settingsWorker.shutdownNow()
        rpcWorker.shutdownNow()
        settingsDialog?.dismiss()
        web.removeJavascriptInterface(BRIDGE)
        web.stopLoading()
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }
}
