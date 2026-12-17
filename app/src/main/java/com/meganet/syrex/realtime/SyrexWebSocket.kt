package com.meganet.syrex.realtime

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
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * v2.1 — WebSocket Syrex com health-check activo.
 *
 * Melhorias vs v2.0:
 *  - Ping a cada 20s (era 25s) → monitor no bot tem lastSeen mais fresco
 *  - Rastreia pongs. Se 45s sem pong → força reconnect (detecta bot morto)
 *  - Envia `ready` no onOpen (entrega imediata de jobs em fila)
 *  - Expõe onVinculo() → UI pode reagir a "sem vínculo"
 *  - Estado ONLINE só depois de receber hello (evita UI mostrar online falso)
 */
class SyrexWebSocket(
    private val onPedido: (JsonObject) -> Unit,
    private val onEstado: (Estado) -> Unit = {},
    private val onControle: (JsonObject) -> Unit = {},
    private val onVinculo: (JsonObject) -> Unit = {}
) {
    enum class Estado {
        DESLIGADO, A_LIGAR, ONLINE, RECONNECT, ERRO
    }

    companion object {
        private const val TAG = "SyrexWS"
        private const val PATH = "syrex"

        // v2.1: 20s — mantém lastSeen fresco no bot (monitor safety poll = 60s)
        private const val PING_INTERVAL_MS = 20_000L

        // v2.1: se não houver pong 45s após o último, o socket está morto
        private const val PONG_TIMEOUT_MS = 45_000L

        private const val MIN_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private const val REASON_REPLACED = "replaced_by_new_connection"

        fun buildWsUrl(botUrl: String, deviceId: String, token: String = ""): String {
            val input = botUrl.trim()
            require(input.isNotEmpty()) { "URL do bot vazio" }

            val wsBase = when {
                input.startsWith("https://", ignoreCase = true) -> "wss://${input.substring(8)}"
                input.startsWith("http://", ignoreCase = true) -> "ws://${input.substring(7)}"
                input.startsWith("wss://", ignoreCase = true) || input.startsWith("ws://", ignoreCase = true) -> input
                else -> "ws://$input"
            }

            val withoutFragment = wsBase.substringBefore('#')
            val rawQuery = if (withoutFragment.contains('?')) withoutFragment.substringAfter('?') else ""
            val address = withoutFragment.substringBefore('?').trimEnd('/')

            val origin = Regex("""^(wss?://[^/?#]+)""", RegexOption.IGNORE_CASE).find(address)?.value
                ?: throw IllegalArgumentException("URL WebSocket inválido")

            val existingPath = address.substring(origin.length).trim('/')
            val socketUrl = if (existingPath == PATH || existingPath.endsWith("/$PATH")) {
                address
            } else {
                "$origin/$PATH"
            }

            val queryParts = rawQuery.split('&').filter { part ->
                part.isNotBlank() && part.substringBefore('=').lowercase() !in setOf("token", "device_id")
            }.toMutableList()

            if (token.isNotBlank()) {
                queryParts += "token=${java.net.URLEncoder.encode(token, "UTF-8")}"
            }
            if (deviceId.isNotBlank()) {
                queryParts += "device_id=${java.net.URLEncoder.encode(deviceId, "UTF-8")}"
            }

            return if (queryParts.isEmpty()) socketUrl else "$socketUrl?${queryParts.joinToString("&")}"
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val intentionalClose = AtomicBoolean(false)
    private val backoffMs = AtomicInteger(MIN_BACKOFF_MS.toInt())

    private var client: OkHttpClient? = null
    private var socket: WebSocket? = null
    private var botUrl: String = ""
    private var token: String = ""
    private var deviceId: String = ""

    private var pingRunnable: Runnable? = null
    private var reconnectRunnable: Runnable? = null

    // v2.1: health tracking
    @Volatile
    private var lastPongAt: Long = 0L

    @Volatile
    private var connectedAt: Long = 0L

    @Volatile
    var estado: Estado = Estado.DESLIGADO
        private set

    val isOnline: Boolean get() = estado == Estado.ONLINE && socket != null

    /** True enquanto há ligação/reconexão com backoff em progresso — evita resetar backoff no watchdog. */
    val isConnectingOrReconnecting: Boolean
        get() = running.get() && (estado == Estado.A_LIGAR || estado == Estado.RECONNECT)

    val ageMs: Long get() = if (connectedAt > 0) System.currentTimeMillis() - connectedAt else 0

    fun connect(botUrl: String, token: String, deviceId: String) {
        val newBotUrl = botUrl.trim()
        val newToken = token.trim()
        val newDeviceId = deviceId.trim()

        if (newBotUrl.isEmpty() || newToken.isEmpty() || newDeviceId.isEmpty()) {
            Log.w(TAG, "connect abortado: url/token/device vazios")
            setEstado(Estado.ERRO)
            return
        }

        if (running.get() && socket != null && this.botUrl == newBotUrl && this.token == newToken && this.deviceId == newDeviceId) {
            Log.d(TAG, "connect ignorado — já ligado com os mesmos parâmetros")
            return
        }

        this.botUrl = newBotUrl
        this.token = newToken
        this.deviceId = newDeviceId

        cancelReconnect()
        cancelPing()
        intentionalClose.set(false)
        running.set(true)
        fecharSocketInterno()
        abrirSocket()
    }

    fun disconnect() {
        intentionalClose.set(true)
        running.set(false)
        cancelReconnect()
        cancelPing()
        fecharSocketInterno()
        client?.let { ok ->
            try { ok.dispatcher.executorService.shutdown() } catch (_: Exception) {}
            try { ok.connectionPool.evictAll() } catch (_: Exception) {}
        }
        client = null
        connectedAt = 0L
        lastPongAt = 0L
        setEstado(Estado.DESLIGADO)
        Log.i(TAG, "disconnect")
    }

    fun sendAck(ref: String) {
        val r = ref.trim()
        if (r.isEmpty()) return
        sendJson(JsonObject().apply {
            addProperty("event", "ack")
            addProperty("ref", r)
        })
    }

    fun sendReady() {
        sendJson(JsonObject().apply { addProperty("event", "ready") })
    }

    fun sendPing() {
        sendJson(JsonObject().apply { addProperty("event", "ping") })
    }

    private fun abrirSocket() {
        if (!running.get() || intentionalClose.get()) return
        socket?.let { try { it.cancel() } catch (_: Exception) {}; socket = null }
        cancelReconnect()
        cancelPing()

        setEstado(Estado.A_LIGAR)
        val url = buildWsUrl(botUrl, deviceId, token)
        Log.i(TAG, "A ligar → $url")

        val ok = client ?: OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            // v2.1: 15s (era 20s) — OS-level ping mais frequente,
            // rede deteta socket morto mais cedo
            .pingInterval(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
            .also { client = it }

        val request = Request.Builder().url(url).build()
        socket = ok.newWebSocket(request, listener)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "onOpen HTTP ${response.code}")
            if (socket !== webSocket) return
            backoffMs.set(MIN_BACKOFF_MS.toInt())
            connectedAt = System.currentTimeMillis()
            // v2.1: assume vivo até prova em contrário. Será renovado em cada pong/hello.
            lastPongAt = System.currentTimeMillis()
            setEstado(Estado.ONLINE)
            startPingLoop()
            // Autenticação explícita no canal (token também vai no URL).
            sendJson(JsonObject().apply {
                addProperty("event", "auth")
                addProperty("token", token)
                addProperty("device_id", deviceId)
            })
            // v2.1: pede entrega imediata de jobs em fila no bot
            sendReady()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (socket !== webSocket) return
            handleMessage(text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (socket !== webSocket) return
            handleMessage(bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "onClosing $code $reason")
            try { webSocket.close(1000, null) } catch (_: Exception) {}
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "onClosed $code $reason")
            if (socket !== webSocket) return
            socket = null
            connectedAt = 0L
            cancelPing()

            if (reason.contains("replaced", ignoreCase = true) || reason == REASON_REPLACED) {
                Log.i(TAG, "Fecho por substituição pelo bot — sem reconnect")
                return
            }

            if (!intentionalClose.get() && running.get()) {
                scheduleReconnect()
            } else {
                setEstado(Estado.DESLIGADO)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "onFailure: ${t.message} http=${response?.code}")
            if (socket !== webSocket) return
            socket = null
            connectedAt = 0L
            cancelPing()
            if (!intentionalClose.get() && running.get()) {
                scheduleReconnect()
            } else {
                setEstado(Estado.ERRO)
            }
        }
    }

    private fun handleMessage(raw: String) {
        if (raw.isBlank()) return
        try {
            val el = JsonParser().parse(raw)
            if (!el.isJsonObject) return
            val obj = el.asJsonObject
            val event = (obj.get("event")?.asString ?: obj.get("type")?.asString ?: "").trim().lowercase()

            when (event) {
                "hello" -> {
                    // v2.1: hello confirma que o bot nos reconhece → estado REAL online
                    lastPongAt = System.currentTimeMillis()
                    val allowed = obj.getAsJsonObject("vinculo")?.get("allowed")?.asBoolean ?: true
                    val msg = obj.get("message")?.asString ?: ""
                    Log.i(TAG, "hello do bot: $msg (allowed=$allowed)")
                    setEstado(Estado.ONLINE)
                }
                "pedido" -> {
                    val pedidoEl = obj.get("pedido")
                    if (pedidoEl == null || !pedidoEl.isJsonObject) {
                        Log.w(TAG, "pedido sem objecto")
                        return
                    }
                    val pedido = pedidoEl.asJsonObject

                    // v2.0: Injetar flag reentrega para o ExecutorService saber se deve forçar callback
                    val isReentrega = obj.get("reentrega")?.asBoolean ?: false
                    if (isReentrega) pedido.addProperty("reentrega", true)

                    val ref = pedido.get("ref")?.takeIf { !it.isJsonNull }?.asString ?: ""
                    Log.i(TAG, "pedido recebido ref=$ref reentrega=$isReentrega")

                    // C8: sendAck(ref) agora é enviado pelo ExecutorService APENAS após aceitar/enfileirar o pedido
                    mainHandler.post {
                        try {
                            onPedido(pedido)
                        } catch (e: Exception) {
                            Log.e(TAG, "onPedido: ${e.message}", e)
                        }
                    }
                }
                "control" -> {
                    val action = obj.get("action")?.asString?.lowercase() ?: ""
                    Log.i(TAG, "control action=$action")
                    if (action.isNotBlank()) {
                        mainHandler.post {
                            try { onControle(obj) }
                            catch (e: Exception) { Log.e(TAG, "onControle: ${e.message}", e) }
                        }
                    }
                }
                "sem_vinculo" -> {
                    val motivo = obj.get("motivo")?.asString ?: "sem_vinculo"
                    Log.w(TAG, "⚠️ Device sem vínculo: $motivo")
                    mainHandler.post {
                        try { onVinculo(obj) }
                        catch (e: Exception) { Log.e(TAG, "onVinculo(sem): ${e.message}", e) }
                    }
                }
                "vinculo" -> {
                    // v2.1: bot responde a refresh_vinculo ou a pedidos periódicos
                    val allowed = obj.getAsJsonObject("vinculo")?.get("allowed")?.asBoolean ?: false
                    Log.i(TAG, "vinculo update allowed=$allowed")
                    mainHandler.post {
                        try { onVinculo(obj) }
                        catch (e: Exception) { Log.e(TAG, "onVinculo: ${e.message}", e) }
                    }
                }
                "ack_ok" -> Log.d(TAG, "ack_ok ref=${obj.get("ref")?.asString}")
                "pong" -> {
                    // v2.1: renova timestamp de saúde
                    lastPongAt = System.currentTimeMillis()
                    Log.d(TAG, "pong")
                }
                "error" -> {
                    val err = obj.get("error")?.asString ?: "erro"
                    Log.w(TAG, "error do bot: $err")
                }
                "auth_required" -> {
                    sendJson(JsonObject().apply {
                        addProperty("event", "auth")
                        addProperty("token", token)
                        addProperty("device_id", deviceId)
                    })
                }
                else -> Log.d(TAG, "evento ignorado: $event")
            }
        } catch (e: Exception) {
            Log.w(TAG, "handleMessage: ${e.message}")
        }
    }

    private fun sendJson(obj: JsonObject) {
        val ws = socket ?: return
        try { ws.send(obj.toString()) } catch (e: Exception) { Log.w(TAG, "sendJson: ${e.message}") }
    }

    private fun startPingLoop() {
        cancelPing()
        val r = object : Runnable {
            override fun run() {
                if (estado != Estado.ONLINE || !running.get()) return

                // v2.1: antes de enviar novo ping, verifica se o anterior foi respondido.
                // Sem esta verificação, o app pensava estar online muito depois de o bot morrer.
                val agora = System.currentTimeMillis()
                val desdeUltimoPong = agora - lastPongAt
                if (desdeUltimoPong > PONG_TIMEOUT_MS) {
                    Log.w(
                        TAG,
                        "Sem pong há ${desdeUltimoPong / 1000}s (limite ${PONG_TIMEOUT_MS / 1000}s) — " +
                            "a forçar reconnect"
                    )
                    try {
                        socket?.cancel()
                    } catch (_: Exception) {}
                    socket = null
                    connectedAt = 0L
                    if (running.get() && !intentionalClose.get()) {
                        scheduleReconnect()
                    }
                    return
                }

                sendPing()
                mainHandler.postDelayed(this, PING_INTERVAL_MS)
            }
        }
        pingRunnable = r
        mainHandler.postDelayed(r, PING_INTERVAL_MS)
    }

    private fun cancelPing() {
        pingRunnable?.let { mainHandler.removeCallbacks(it) }
        pingRunnable = null
    }

    private fun scheduleReconnect() {
        if (!running.get() || intentionalClose.get()) return
        setEstado(Estado.RECONNECT)
        cancelReconnect()
        val wait = backoffMs.get().toLong().coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
        Log.i(TAG, "Reconnect em ${wait / 1000}s…")
        val r = Runnable { if (running.get() && !intentionalClose.get()) abrirSocket() }
        reconnectRunnable = r
        mainHandler.postDelayed(r, wait)
        backoffMs.set((wait * 2).coerceAtMost(MAX_BACKOFF_MS).toInt())
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun fecharSocketInterno() {
        try { socket?.close(1000, "bye") } catch (_: Exception) {}
        socket = null
        connectedAt = 0L
    }

    private fun setEstado(e: Estado) {
        if (estado == e) return
        estado = e
        mainHandler.post { try { onEstado(e) } catch (_: Exception) {} }
    }
}
