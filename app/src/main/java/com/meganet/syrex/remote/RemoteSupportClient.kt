package com.meganet.syrex.remote

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

class RemoteSupportClient(
    private val onCommand: (cmd: String, x: Float, y: Float, x1: Float, y1: Float, x2: Float, y2: Float) -> Unit = { _, _, _, _, _, _, _ -> },
    private val onStatus: (String) -> Unit = {}
) {
    companion object {
        private const val TAG = "RemoteSupportClient"
        private const val PATH = "remote-support"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var client: OkHttpClient? = null
    private var socket: WebSocket? = null
    private var botUrl: String = ""
    private var token: String = ""
    private var deviceId: String = ""
    private var tenantId: String = ""
    @Volatile private var running = false
    @Volatile private var autoAuthorize = false
    @Volatile private var pendingAuthorize = false

    fun setAutoAuthorize(enabled: Boolean) { autoAuthorize = enabled }

    fun connect(botUrl: String, token: String, deviceId: String, tenantId: String = "") {
        if (botUrl.isBlank() || token.isBlank() || deviceId.isBlank()) return
        this.botUrl = botUrl.trim(); this.token = token.trim(); this.deviceId = deviceId.trim(); this.tenantId = tenantId.trim()
        running = true
        openSocket()
    }

    fun disconnect() {
        running = false
        try { socket?.close(1000, "bye") } catch (_: Exception) {}
        socket = null
    }

    fun isConnected(): Boolean = socket != null

    fun sendFrame(base64Jpeg: String) {
        val ws = socket ?: return
        try {
            val obj = JsonObject().apply {
                addProperty("event", "frame")
                addProperty("data", base64Jpeg)
            }
            ws.send(obj.toString())
        } catch (e: Exception) { Log.w(TAG, "sendFrame: ${e.message}") }
    }

    fun sendAuthorizeOwner(minutes: Int = 30): Boolean {
        val ws = socket
        if (ws == null) {
            pendingAuthorize = true
            Log.w(TAG, "sendAuthorizeOwner: sem ligacao; fica pendente")
            return false
        }
        return try {
            val obj = JsonObject().apply {
                addProperty("event", "authorize_owner")
                addProperty("minutes", minutes)
            }
            val enviado = ws.send(obj.toString())
            pendingAuthorize = !enviado
            Log.i(TAG, "authorize_owner enviado=$enviado minutes=$minutes")
            enviado
        } catch (e: Exception) {
            pendingAuthorize = true
            Log.w(TAG, "sendAuthorizeOwner: ${e.message}")
            false
        }
    }

    fun sendRevokeOwner() {
        val ws = socket ?: return
        try {
            val obj = JsonObject().apply { addProperty("event", "revoke_owner") }
            ws.send(obj.toString())
        } catch (e: Exception) { Log.w(TAG, "sendRevokeOwner: ${e.message}") }
    }

    private fun openSocket() {
        if (!running) return
        val wsBase = when {
            botUrl.startsWith("https://", true) -> "wss://${botUrl.substring(8)}"
            botUrl.startsWith("http://", true) -> "ws://${botUrl.substring(7)}"
            botUrl.startsWith("wss://", true) || botUrl.startsWith("ws://", true) -> botUrl
            else -> "ws://$botUrl"
        }.trimEnd('/')
        val origin = Regex("^(wss?://[^/?#]+)", RegexOption.IGNORE_CASE).find(wsBase)?.value ?: return
        val address = wsBase.substringBefore('?')
        val socketUrl = if (address.endsWith("/$PATH")) address else "$origin/$PATH"
        val url = "$socketUrl?token=${java.net.URLEncoder.encode(token, "UTF-8")}&tenantId=${java.net.URLEncoder.encode(tenantId, "UTF-8")}&deviceId=${java.net.URLEncoder.encode(deviceId, "UTF-8")}&device_id=${java.net.URLEncoder.encode(deviceId, "UTF-8")}&role=syrex"
        Log.i(TAG, "connect -> $url")

        val ok = client ?: OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build().also { client = it }

        val request = Request.Builder().url(url).build()
        socket = ok.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socket !== webSocket) return
                onStatus("online")
                Log.i(TAG, "onOpen ${response.code}")
                if (autoAuthorize || pendingAuthorize) {
                    pendingAuthorize = false
                    sendAuthorizeOwner(30)
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (socket !== webSocket) return
                handleMessage(text)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket !== webSocket) return
                socket = null
                onStatus("offline")
                if (running) mainHandler.postDelayed({ openSocket() }, 5000)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket !== webSocket) return
                socket = null
                onStatus("erro")
                if (running) mainHandler.postDelayed({ openSocket() }, 5000)
            }
        })
    }

    private fun handleMessage(raw: String) {
        if (raw.isBlank()) return
        try {
            val obj = JsonParser().parse(raw).asJsonObject
            val event = (obj.get("event")?.asString ?: obj.get("type")?.asString ?: "").trim().lowercase()
            when (event) {
                "command" -> {
                    val cmd = (obj.get("cmd")?.asString ?: "").trim().lowercase()
                    val x = obj.get("x")?.asFloat ?: 0f
                    val y = obj.get("y")?.asFloat ?: 0f
                    val x1 = obj.get("x1")?.asFloat ?: 0f
                    val y1 = obj.get("y1")?.asFloat ?: 0f
                    val x2 = obj.get("x2")?.asFloat ?: 0f
                    val y2 = obj.get("y2")?.asFloat ?: 0f
                    mainHandler.post { onCommand(cmd, x, y, x1, y1, x2, y2) }
                }
                "tap" -> mainHandler.post { onCommand("tap", obj.get("x")?.asFloat ?: 0f, obj.get("y")?.asFloat ?: 0f, 0f, 0f, 0f, 0f) }
                "swipe" -> mainHandler.post { onCommand("swipe", 0f, 0f, obj.get("x1")?.asFloat ?: 0f, obj.get("y1")?.asFloat ?: 0f, obj.get("x2")?.asFloat ?: 0f, obj.get("y2")?.asFloat ?: 0f) }
                "back" -> mainHandler.post { onCommand("back", 0f, 0f, 0f, 0f, 0f, 0f) }
                "home" -> mainHandler.post { onCommand("home", 0f, 0f, 0f, 0f, 0f, 0f) }
            }
        } catch (e: Exception) { Log.w(TAG, "handleMessage: ${e.message}") }
    }
}
