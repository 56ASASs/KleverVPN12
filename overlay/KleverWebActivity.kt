package com.v2ray.ang.klever

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.V2RayServiceManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Главный экран: страница KleverVPN в WebView. Туннель создаёт v2rayNG (Xray + tun2socks). */
class KleverWebActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var pendingKey: String? = null

    private val vpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val key = pendingKey
            pendingKey = null
            if (result.resultCode == RESULT_OK && key != null) startVpn(key)
            else sendState("error", "Разрешение на VPN не выдано")
        }

    // Состояние сервиса v2rayNG (числа = MSG_STATE_* из AppConfig)
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.getIntExtra("key", 0)) {
                31, 11 -> sendState("connected", "")
                32 -> sendState("error", "Ядро не запустилось: ключ не подходит или сервер недоступен")
                41 -> sendState("disconnected", "")
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0d1017")
        window.navigationBarColor = Color.parseColor("#0d1017")

        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0d1017"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    launchExternal(r.url.toString()); return true
                }
            }
            addJavascriptInterface(Bridge(), "Android")
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        runCatching {
            ContextCompat.registerReceiver(
                this, stateReceiver, IntentFilter("com.v2ray.ang.action.activity"),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stateReceiver) }
        web.destroy()
        super.onDestroy()
    }

    /** Ключ со страницы → в хранилище v2rayNG → запуск его VPN-сервиса. */
    private fun startVpn(key: String) {
        Thread {
            try {
                val imported = AngConfigManager.importBatchConfig(key, "", false).first
                if (imported <= 0) {
                    sendState("error", "Не удалось разобрать ключ"); return@Thread
                }
                val guid = MmkvManager.getServerList().firstOrNull()
                    ?: run { sendState("error", "Ключ не сохранился"); return@Thread }
                MmkvManager.setSelectServer(guid)
                V2RayServiceManager.startVService(this)
            } catch (e: Throwable) {
                sendState("error", e.message ?: e.javaClass.simpleName)
            }
        }.start()
    }

    private fun sendState(state: String, msg: String) = runOnUiThread {
        web.evaluateJavascript(
            "window.onVpnState && window.onVpnState(${JSONObject.quote(state)}, ${JSONObject.quote(msg)})",
            null
        )
    }

    private val externalSchemes = setOf(
        "https", "http", "tg", "happ", "incy", "v2raytun", "v2rayng",
        "hiddify", "streisand", "sing-box", "clash", "flclash"
    )

    private fun launchExternal(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in externalSchemes) return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }

    @SuppressLint("HardwareIds")
    private fun hwid(): String =
        Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "klever-device"

    /** Методы, которые страница вызывает как window.Android.* */
    inner class Bridge {

        @JavascriptInterface
        fun connect(key: String) = runOnUiThread {
            val consent = VpnService.prepare(this@KleverWebActivity)
            if (consent != null) {
                pendingKey = key
                vpnPermission.launch(consent)
            } else startVpn(key)
        }

        @JavascriptInterface
        fun disconnect() {
            runCatching { V2RayServiceManager.stopVService(this@KleverWebActivity) }
        }

        @JavascriptInterface
        fun openUrl(url: String) = runOnUiThread { launchExternal(url) }

        @JavascriptInterface
        fun openExternal(url: String) = openUrl(url)

        @JavascriptInterface
        fun copy(text: String) = runOnUiThread {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("KleverVPN", text))
        }

        @JavascriptInterface
        fun paste(): String = try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.getItemAt(0)?.coerceToText(this@KleverWebActivity)?.toString() ?: ""
        } catch (e: Exception) { "" }

        /** Подписка так, как её просит Happ: его User-Agent и данные устройства (HWID). Возвращает JSON. */
        @JavascriptInterface
        fun httpGetFull(url: String): String = try {
            require(url.startsWith("https://") || url.startsWith("http://"))
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "Happ/2.7.0")
            c.setRequestProperty("Accept", "*/*")
            c.setRequestProperty("x-hwid", hwid())
            c.setRequestProperty("x-device-os", "Android")
            c.setRequestProperty("x-ver-os", Build.VERSION.RELEASE)
            c.setRequestProperty("x-device-model", Build.MODEL)
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
            val body = stream.use { it.readBytes().take(3_000_000).toByteArray().toString(Charsets.UTF_8) }
            val hs = JSONObject()
            c.headerFields.forEach { (k, v) -> if (k != null && v != null) hs.put(k.lowercase(), v.joinToString(", ")) }
            JSONObject().put("code", code).put("headers", hs).put("body", body).toString()
        } catch (e: Exception) {
            JSONObject().put("code", 0).put("error", e.message ?: e.javaClass.simpleName).toString()
        }
    }
}
