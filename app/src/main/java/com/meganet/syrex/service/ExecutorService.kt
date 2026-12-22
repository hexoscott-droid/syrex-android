package com.meganet.syrex.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.net.wifi.WifiManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.meganet.syrex.MainActivity
import com.meganet.syrex.R
import com.meganet.syrex.api.ApiClient
import kotlinx.coroutines.sync.withLock
import com.meganet.syrex.data.Autorizacao
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.data.MotivoSim
import com.meganet.syrex.data.RetryPolicy
import com.meganet.syrex.data.SimCapabilities
import com.meganet.syrex.data.SplitPlanner
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.license.LicenseManager
import com.meganet.syrex.model.Licenca
import com.meganet.syrex.model.Pedido
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.realtime.SyrexWebSocket
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.stats.StatsManager
import com.meganet.syrex.ussd.SyrexAccessibilityService
import com.meganet.syrex.ussd.TransferEngine
import com.meganet.syrex.ussd.UssdScreen
import com.meganet.syrex.ussd.TransferRequest
import com.meganet.syrex.ussd.TransferResult
import com.meganet.syrex.util.CallbackQueue
import com.meganet.syrex.util.DeviceId
import com.meganet.syrex.util.Formatters
import com.meganet.syrex.util.NetworkGate
import com.meganet.syrex.util.SyrexLog
import com.meganet.syrex.voice.TtsManager
import com.meganet.syrex.voice.VoiceEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Calendar

class ExecutorService : Service() {

    companion object {
        private const val TAG = "SyrexService"
        private const val NOTIF_ID = 1001
        private const val CHANNEL_ID = "syrex_foreground"

        const val ACTION_START = "com.meganet.syrex.action.START"
        const val ACTION_STOP = "com.meganet.syrex.action.STOP"

        // 3.8 · A0c — o SMS e a consulta precisam de acordar a retoma sem
        // esperar pelo watchdog de 15 s.
        @Volatile
        private var instanciaViva: ExecutorService? = null

        fun pedirVerificacaoCreditoSeACorrer(motivo: String = "") {
            instanciaViva?.pedirVerificacaoCredito(motivo)
        }

        private const val DELAY_POS_USSD_MS = 600L    // USSD rápido (era 2s)
        private const val REDE_TIMEOUT_MS = 120_000L
        private val RETRY_INTERVALOS = longArrayOf(0L, 8_000L, 20_000L, 40_000L, 90_000L)
        private const val POLL_MS_SEM_WS = 15_000L
        private const val POLL_MS_COM_WS = 45_000L

        // v2.1: watchdog 15s (era 30s) — reconnect WS mais rápido após morte silenciosa
        private const val WATCHDOG_INTERVAL_MS = 15_000L

        // v2.2 PONTO 7: anti-travamento a cada 30s (era 60s)
        private const val ANTI_TRAVAMENTO_INTERVAL_MS = 30_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var estadoAtual: String = "LIVRE"
            private set

        @Volatile
        var refAtual: String = ""
            private set

        @Volatile
        var wsEstado: String = "—"
            private set
    }

    private lateinit var settings: SyrexSettings
    private lateinit var contador: ContadorStore
    private lateinit var stats: StatsManager
    private lateinit var pedidos: PedidoStore
    // 3.3 — prova por ref: a resposta da operadora e o saldo não podem morrer
    // dentro do TransferResult antes de chegarem ao detalhe do pedido.
    private val evidenciaDoEnvio =
        java.util.concurrent.ConcurrentHashMap<String, Triple<Int?, Int?, String>>()

    private fun guardarEvidencia(ref: String, r: TransferResult) {
        try {
            if (ref.isBlank()) return
            evidenciaDoEnvio[ref] = Triple(r.saldoAntes, r.saldoDepois, r.respostaOperadora.take(500))
            if (evidenciaDoEnvio.size > 200) {
                val corte = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
                pedidos.todos().filter { it.criadoEm < corte }.forEach { evidenciaDoEnvio.remove(it.ref) }
            }
            val actual = pedidos.porRef(ref) ?: return
            pedidos.substituir(
                actual.copy(
                    respostaOperadora = r.respostaOperadora.take(500),
                    saldoAntesMb = r.saldoAntes ?: actual.saldoAntesMb,
                    saldoDepoisMb = r.saldoDepois ?: actual.saldoDepoisMb
                )
            )
        } catch (e: Exception) {
            android.util.Log.w(TAG, "prova do envio não gravada: ${e.message}")
        }
    }
    private lateinit var filaLocal: FilaLocalStore
    private lateinit var tts: TtsManager
    private lateinit var transferEngine: TransferEngine
    private lateinit var licenseManager: LicenseManager

    private val retryCounterMemoria = mutableMapOf<String, Int>()
    private val enviosPorRef = mutableMapOf<String, Int>()
    private val ultimoMotivoMemoria = mutableMapOf<String, String>()
    // ANTI-DUPLICAÇÃO: refs atualmente em execução (impede WS/Poll de re-enfileirar durante USSD)
    private val refsEmExecucao = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun transferResultDeExistente(existente: Pedido): TransferResult {
        val ehParcial = existente.motivo.startsWith("parcial_") ||
            existente.motivo.startsWith("mb_reduzido_")
        val (statusStr, estadoStr) = when {
            ehParcial -> "PARCIAL" to "PARCIAL"
            existente.status == Pedido.Status.OK -> "OK" to "SUCESSO"
            existente.status == Pedido.Status.INDETERMINADO -> "INDETERMINADO" to "INDETERMINADO"
            existente.status == Pedido.Status.LIMITE -> "LIMITE" to "LIMITE"
            else -> "ERRO" to "FALHA"
        }
        return TransferResult(
            status = statusStr,
            estado = estadoStr,
            sim = existente.sim,
            erroMotivo = existente.motivo,
            saldoAntes = 0,
            saldoDepois = null,
            respostaOperadora = existente.erroTexto
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pollJob: Job? = null
    private var watchdogJob: Job? = null

    // 3.7 · E — falhas recentes, para parar antes de queimar tentativas e MB
    private val falhasRecentes = ArrayDeque<Long>()
    private var sucessosSeguidos = 0
    private var falhasSeguidas = 0
    private val JANELA_FALHAS_MS = 10 * 60 * 1000L

    /** Regista o desfecho de um envio. Chamado só pelo motor, após o resultado. */
    private fun registarDesfecho(sucesso: Boolean, ref: String) {
        synchronized(falhasRecentes) {
            val agora = System.currentTimeMillis()
            if (sucesso) {
                sucessosSeguidos++
                falhasSeguidas = 0
                // um envio bom limpa a pausa automática: não ficar preso
                if (settings.pausaOperacional &&
                    (settings.pausaOperacionalMotivo == "falhas_3_seguidas" ||
                     settings.pausaOperacionalMotivo == "falhas_5_em_10min")
                ) {
                    settings.limparPausaOperacional()
                    settings.servicoPausado = false
                    SyrexLog.i("PAUSA", "levantada — envio com sucesso ($ref)")
                    Log.i(TAG, "Pausa automática levantada por sucesso")
                    actualizarNotificacao()
                }
                return
            }
            sucessosSeguidos = 0
            falhasSeguidas++
            falhasRecentes.addLast(agora)
            while (falhasRecentes.isNotEmpty() && agora - falhasRecentes.first() > JANELA_FALHAS_MS) {
                falhasRecentes.removeFirst()
            }
            val naJanela = falhasRecentes.size
            val motivo = when {
                falhasSeguidas >= 3 -> "falhas_3_seguidas"
                naJanela >= 5 -> "falhas_5_em_10min"
                else -> null
            }
            if (motivo != null && !settings.pausaOperacional) {
                settings.activarPausaOperacional(motivo)
                settings.servicoPausado = true
                SyrexLog.w("PAUSA", "AUTOMÁTICA motivo=$motivo seguida=$falhasSeguidas janela=$naJanela ref=$ref")
                Log.w(TAG, "Pausa automática: $motivo (seguidas=$falhasSeguidas, 10min=$naJanela)")
                actualizarNotificacao()
                tts.falar(
                    VoiceEvent.FALHA,
                    mapOf(
                        "MOTIVO" to "3.7 · $falhasSeguidas falhas seguidas. Motor em pausa. " +
                            (settings.pausaOperacionalMotivo.replace("_", " "))
                    )
                )
            }
        }
    }
    private var antiTravamentoJob: Job? = null
    private var filaJob: Job? = null
    private var filaLocalJob: Job? = null
    private var webSocket: SyrexWebSocket? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var busy = false

    @Volatile
    private var transferenciaEmCurso = false

    private var falhasConsecutivas = 0
    private var backoffAtualMs = POLL_MS_SEM_WS

    // v2.1: listener de rede — dispara reconnect quando rede volta
    private var networkListenerRegistered = false
    private val networkListener: (NetworkGate.Estado) -> Unit = { estado ->
        try {
            if (estado == NetworkGate.Estado.ONLINE && isRunning) {
                scope.launch {
                    reverApos.clear()
                    proximaRevisao = 0L
                    delay(500L) // estabilização
                    if (!isRunning) return@launch
                    // Nada de transferências antigas executa ao voltar a rede.
                    filaLocal.limparTransferenciasPendentes()
                    val ws = webSocket
                    if (ws != null && !ws.isOnline && settings.usaWebSocket()) {
                        Log.i(TAG, "🔄 Rede voltou — forçando reconnect WS imediato")
                        SyrexLog.i("WS", "reconnect por retorno de rede")
                        ws.connect(settings.botUrl, settings.tokenEfetivo(), settings.deviceId)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "networkListener: ${e.message}")
        }
    }

    private val contadorEnviosVoz by lazy {
        getSharedPreferences("syrex_voice_counter", Context.MODE_PRIVATE)
    }

    // SYREX_PAID_EXECUTOR_025
    private fun paidRef(ref: String): Boolean = Regex("PX1-[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}").matches(ref)
    private fun enfileirarCallbackDuravel(ref: String, body: JsonObject) {
        identificar(body.str("ref", ref), body)
        if (com.meganet.syrex.util.PaidOutbox.owns(ref)) com.meganet.syrex.util.PaidOutbox.put(ref, body)
        else CallbackQueue.adicionar(ref, body)
    }
    private fun removerCallbackDuravel(ref: String, body: JsonObject) {
        if (com.meganet.syrex.util.PaidOutbox.owns(ref)) com.meganet.syrex.util.PaidOutbox.remove(ref, body)
        else CallbackQueue.remover(ref)
    }
    private fun temCallbacksPendentes(): Boolean = CallbackQueue.temPendentes() || com.meganet.syrex.util.PaidOutbox.size() > 0
    private fun persistirResultadoPago(req: TransferRequest, r: TransferResult) {
        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("device_id", settings.deviceId)
            addProperty("ref", req.ref)
            addProperty("numero", req.numero)
            addProperty("mb", req.mb)
            val finalStatus = if (pedidos.porRef(req.ref)?.status == Pedido.Status.OK) "OK" else r.status
            val finalEstado = if (finalStatus == "OK") "SUCESSO" else r.estado
            addProperty("status", finalStatus)
            addProperty("estado", finalEstado)
            addProperty("sim", r.sim)
            addProperty("erro_motivo", r.erroMotivo)
            addProperty("erro_texto", r.respostaOperadora.take(500))
            addProperty("resposta_operadora", r.respostaOperadora.take(1000))
            addProperty("verificacao_recomendada", r.verificacaoRecomendada)
            if (r.status == "PARCIAL") {
                addProperty("parcial", true)
                addProperty("mb_transferidos", r.mbReal.coerceIn(0, req.mb))
                addProperty("mb_falhados", (req.mb - r.mbReal).coerceAtLeast(0))
            }
        }
        enfileirarCallbackDuravel(req.ref, body)
    }
    private fun guardarPagoAntesRemoverFila(obj: JsonObject) {
        val ref = obj.str("ref")
        if (!paidRef(ref) || pedidos.devolvido(ref) || pedidos.porRef(ref) != null) return
        pedidos.preparar(Pedido(ref=ref, numero=obj.str("numero"), mb=obj.intVal("mb"),
            sim="1", tentativa=1, status=Pedido.Status.PENDENTE, motivo=PedidoStore.MOTIVO_RETOMAR,
            tipoPacote=TipoPacote.deTexto(obj.str("tipoPacote")), produtoId=obj.str("produtoId"), precoMT=obj.intVal("precoMT")))
    }
    private fun restaurarPagosSeguros025() {
        for (p in pedidos.todos()) {
            if (!paidRef(p.ref) || p.status != Pedido.Status.PENDENTE || p.motivo != PedidoStore.MOTIVO_RETOMAR) continue
            val obj = JsonObject().apply {
                addProperty("acao","transferir");addProperty("ref",p.ref);addProperty("numero",p.numero)
                addProperty("mb",p.mb);addProperty("sim",p.sim);addProperty("tentativa",1)
                addProperty("tipoPacote",p.tipoPacote.name);addProperty("produtoId",p.produtoId);addProperty("precoMT",p.precoMT)
            }
            filaLocal.adicionar(obj.toString())
        }
    }
    private fun devolverPedidoAoBot(obj: JsonObject, sim: String, motivo: String): Boolean {
        if (!settings.devolverPedido) return false
        val ref = obj.str("ref")
        val tentativa = obj.intVal("tentativa", 1)
        val reentrega = obj.boolVal("reentrega", false)
        if (ref.isBlank() || obj.str("numero").isBlank() || obj.intVal("mb") <= 0 ||
            tentativa != 1 || reentrega) return false
        val saldos = transferEngine.balanceStore()
        val body = JsonObject().apply {
            addProperty("status", "DEVOLVER")
            addProperty("estado", "DEVOLVER")
            addProperty("device_id", settings.deviceId)
            addProperty("ref", ref)
            addProperty("numero", obj.str("numero"))
            addProperty("mb", obj.intVal("mb"))
            addProperty("sim", sim)
            addProperty("tentativa", tentativa)
            addProperty("tipoPacote", obj.str("tipoPacote", obj.str("tipo_pacote", "DIARIO")))
            addProperty("produtoId", obj.str("produtoId", obj.str("produto_id")))
            addProperty("precoMT", obj.intVal("precoMT", obj.intVal("preco_mt")))
            addProperty("motivo", motivo)
            addProperty("erro_motivo", motivo)
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
            addProperty("limite_sim1", contador.limiteSim1())
            addProperty("limite_sim2", contador.limiteSim2())
            for (id in listOf("1", "2")) {
                val saldo = saldos.get(id)
                addProperty("saldo_sim$id", saldo.mb ?: -1)
                addProperty("saldo_mt_sim$id", saldo.mt ?: -1f)
                addProperty("contador_sim$id", contador.count(id))
                addProperty("limite_sim$id", contador.limite(id))
            }
            addProperty("timestamp", System.currentTimeMillis() / 1000)
        }
        identificar(ref, body)
        val jaDevolvido = pedidos.devolvido(ref)
        if (!pedidos.devolver(ref, tentativa, reentrega, body, settings.botUrl)) return false
        com.meganet.syrex.util.Heartbeat.enviarAgora(
            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
        )
        if (!jaDevolvido) {
            val motivoHumano = com.meganet.syrex.util.ErrorTranslator
                .traduzirMotivoTexto(motivo)
                .ifBlank { motivo.replace('_', ' ') }
            com.meganet.syrex.util.AuditLog.event(
                ref, "DEVOLVIDO",
                "motivo" to motivo,
                "sim" to sim
            )
            SyrexLog.i("DEVOLVER", "Pedido $ref devolvido ao bot — motivo: $motivoHumano (código: $motivo)")
            try {
                tts.falar(VoiceEvent.DEVOLVENDO_PEDIDO, mapOf("MOTIVO" to motivoHumano))
            } catch (_: Exception) {
            }
        }
        return true
    }

    private suspend fun processarPago025(ref: String, numero: String, mb: Int, tentativa: Int,
        tipo: TipoPacote, produtoId: String, precoMT: Int, reentrega: Boolean, obj: JsonObject) {
        if (reentrega || tentativa != 1 || !Regex("2588[45][0-9]{7}").matches(numero) || mb <= 0 ||
            tipo !in setOf(TipoPacote.DIARIO, TipoPacote.SEMANAL, TipoPacote.MENSAL) ||
            (tipo == TipoPacote.DIARIO && mb > 10240)) {
            enviarCallbackErro(ref,numero,mb,tentativa,estado="FALHA",motivo="pedido_pago_invalido")
            return
        }
        val produto = if (tipo == TipoPacote.DIARIO) null else {
            com.meganet.syrex.products.PackageCatalog.porId(produtoId)
                ?: com.meganet.syrex.products.PackageCatalog.porTipoEPreco(tipo, precoMT)
        }
        if (tipo != TipoPacote.DIARIO && (produto == null || produto.tipo != tipo || !produto.disponivel || produto.precoMT <= 0)) {
            enviarCallbackErro(ref,numero,mb,tentativa,estado="FALHA",motivo="produto_pago_nao_configurado")
            return
        }
        // O volume é comercial; o preço operacional vem do produto configurado no App.
        val custo = produto?.precoMT ?: 0
        val bs = transferEngine.balanceStore()
        fun disponivel(sim: String): Boolean = if (tipo == TipoPacote.DIARIO) {
            contador.podeTransferir(sim) && (bs.get(sim).mb ?: -1) >= mb
        } else (bs.get(sim).mt ?: -1f) >= custo.toFloat()
        val sim = when { disponivel("1") -> "1"; disponivel("2") -> "2"; else -> null }
        if (sim == null) {
            val limite = tipo == TipoPacote.DIARIO && !contador.podeTransferir("1") && !contador.podeTransferir("2")
            val motivo = when {
                limite -> "limite_contadores"
                tipo == TipoPacote.DIARIO -> "mb_insuficiente"
                else -> "mt_insuficiente"
            }
            if (devolverPedidoAoBot(obj, obj.str("sim", "1"), motivo)) return
            pedidos.preparar(Pedido(ref=ref,numero=numero,mb=mb,sim="1",tentativa=1,
                status=if(limite) Pedido.Status.AGUARDA_LIMITE else Pedido.Status.AGUARDA_CREDITO,
                tipoPacote=tipo,produtoId=produto?.id ?: produtoId,precoMT=custo))
            if (limite) enviarCallbackLimite(ref,numero,mb,1,"limite_contadores")
            else {
                val body = JsonObject().apply {
                    addProperty("token",settings.tokenEfetivo());addProperty("device_id",settings.deviceId)
                    addProperty("ref",ref);addProperty("numero",numero);addProperty("mb",mb);addProperty("sim","1")
                    addProperty("status","AGUARDA_CREDITO")
                    addProperty("estado",if(tipo==TipoPacote.DIARIO) "SALDO_INSUFICIENTE_MB" else "SEM_CREDITO_MT")
                    addProperty("erro_motivo",if(tipo==TipoPacote.DIARIO) "mb_insuficiente" else "sem_credito_mt")
                }
                enfileirarCallbackDuravel(ref,body)
            }
            actualizarNotificacao()
            return
        }
        consultarBot(obj, sim)
        pedidos.preparar(Pedido(ref=ref,numero=numero,mb=mb,sim=sim,tentativa=1,
            status=Pedido.Status.INICIANDO,tipoPacote=tipo,produtoId=produto?.id ?: "",precoMT=custo))
        synchronized(this) { busy=true;estadoAtual="PAGO SIM$sim ref=$ref";refAtual=ref }
        actualizarNotificacao()
        executarTransferencia(TransferRequest(ref=ref,numero=numero,mb=mb,preferredSim=sim,tentativa=1,
            tipoPacote=tipo,produtoId=produto?.id ?: "",precoMT=custo),pedidoJsonOrigem=obj)
    }

    private fun numeroEnvioPara(ref: String): Int {
        return enviosPorRef.getOrPut(ref) {
            val proximo = contadorEnviosVoz.getInt("numero_envio", 0) + 1
            contadorEnviosVoz.edit().putInt("numero_envio", proximo).apply()
            proximo
        }
    }

    private fun JsonObject.strOrNull(key: String): String? {
        val el = get(key) ?: return null
        if (el.isJsonNull) return null
        return try { el.asString } catch (_: Exception) { null }
    }

    private fun JsonObject.str(key: String, default: String = ""): String =
        strOrNull(key) ?: default

    private fun JsonObject.intVal(key: String, default: Int = 0): Int {
        val el = get(key) ?: return default
        if (el.isJsonNull) return default
        return try { el.asInt } catch (_: Exception) {
            try { el.asString.toInt() } catch (_: Exception) { default }
        }
    }

    private fun JsonObject.boolVal(key: String, default: Boolean = false): Boolean {
        val el = get(key) ?: return default
        if (el.isJsonNull) return default
        return try { el.asBoolean } catch (_: Exception) { default }
    }

    private fun formatarVolume(mb: Int, tipo: TipoPacote): String {
        if (tipo == TipoPacote.TRANSFER_MT) return "$mb MT"
        if (mb >= 1024) {
            val gb = mb / 1024.0
            return if (gb == gb.toInt().toDouble()) "${gb.toInt()} GB"
            else String.format(java.util.Locale.getDefault(), "%.1f GB", gb)
        }
        return "$mb MB"
    }

    // ============================================================
    // CICLO DE VIDA
    // ============================================================
    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate")
        instanciaViva = this   // 3.8 · A0 — permite acordar a retoma de fora
        settings = SyrexSettings(applicationContext)
        com.meganet.syrex.util.CacheSync.registrar(applicationContext)
        contador = ContadorStore(settings)
        stats = StatsManager(settings)
        pedidos = PedidoStore(applicationContext)
        filaLocal = FilaLocalStore(applicationContext)
        tts = TtsManager.get(applicationContext, settings)
        transferEngine = TransferEngine(applicationContext)
        licenseManager = LicenseManager(applicationContext, settings)

        SyrexLog.init(applicationContext)
        com.meganet.syrex.products.PackageCatalog.init(applicationContext)
        NetworkGate.init(applicationContext)
        CallbackQueue.init(applicationContext)
        com.meganet.syrex.util.PaidOutbox.init(applicationContext)
        com.meganet.syrex.util.FalhaNotifier.init(applicationContext)
        DeviceId.ensure(applicationContext, settings)

        // v2.4 — observabilidade
        com.meganet.syrex.util.AuditLog.init(applicationContext)

        // v2.1: registar listener de rede para reconnect rápido
        try {
            NetworkGate.addListener(networkListener)
            networkListenerRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "registo network listener: ${e.message}")
        }

        SyrexLog.i("SVC", "onCreate rede=${NetworkGate.estadoAtual} modo=${settings.modoEntrega} fila=${filaLocal.tamanho()}")
        // EXECUÇÃO SEGURA V1 — ao abrir o app, descartar transferências locais antigas.
        filaLocal.descartarTransferenciasAntigas()

        if (temCallbacksPendentes()) {
            // Callbacks pendentes correm em background sem travar busy
            Log.w(TAG, "Há ${CallbackQueue.tamanho()} callbacks pendentes de sessão anterior (processando em background)")
            SyrexLog.w("CB", "pendentes sessão anterior=${CallbackQueue.tamanho()} (background)")
        }
        criarCanalNotificacao()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        Log.i(TAG, "onStartCommand action=$action")
        when (action) {
            ACTION_STOP -> {
                pararServico()
                return START_NOT_STICKY
            }
            else -> {
                if (isRunning) {
                    Log.d(TAG, "Já está a correr, ignorando")
                    return START_STICKY
                }
                arrancar()
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Log.i(TAG, "onDestroy")
        if (instanciaViva === this) instanciaViva = null   // 3.8 · A7
        SyrexLog.i("SVC", "onDestroy")
        isRunning = false
        pollJob?.cancel()
        watchdogJob?.cancel()
        antiTravamentoJob?.cancel()
        filaJob?.cancel()
        filaLocalJob?.cancel()
        webSocket?.disconnect()
        webSocket = null
        libertarWakeLock()
        settings.servicoACorrer = false

        // v2.1: remover listener de rede
        if (networkListenerRegistered) {
            try { NetworkGate.removeListener(networkListener) } catch (_: Exception) {}
            networkListenerRegistered = false
        }

        // v2.1: cancelar scope inteiro — garante que nenhum coroutine fica pendente
        try {
            scope.cancel()
        } catch (_: Exception) {}

        super.onDestroy()
    }

    private fun arrancar() {
        // Licença bloqueada (servidor active:false ou data local expirada) → não arranca.
        val motivoLicenca = licenseManager.motivoBloqueio()
        if (motivoLicenca != null) {
            SyrexLog.w("SVC", "arranque recusado — licença bloqueada ($motivoLicenca)")
            Log.w(TAG, "arranque recusado — licença bloqueada ($motivoLicenca)")
            settings.motorOn = false
            settings.servicoACorrer = false
            pararServico()
            return
        }

        val recuperacao = pedidos.recuperarInterrompidos()
        if (recuperacao.pendentesSeguros > 0 || recuperacao.indeterminados > 0) {
            SyrexLog.w(
                "RECOVERY",
                "recuperados=${recuperacao.pendentesSeguros} indeterminados=${recuperacao.indeterminados}"
            )
            Log.w(
                TAG,
                "Recuperação: ${recuperacao.pendentesSeguros} pedido(s) seguros; " +
                    "${recuperacao.indeterminados} INDETERMINADO(s) — NÃO serão reenviados"
            )
        }

        if (recuperacao.indeterminados > 0) {
            scope.launch {
                val indeterminados = pedidos.todos().filter {
                    it.status == Pedido.Status.INDETERMINADO && (
                        it.motivo.contains("Interrompido", ignoreCase = true) ||
                        it.motivo.contains("Interrupção", ignoreCase = true)
                    )
                }
                for (p in indeterminados) {
                    enviarAlertaIndeterminado(
                        ref = p.ref,
                        numero = p.numero,
                        mb = p.mb,
                        sim = p.sim,
                        motivo = p.motivo,
                        origem = "recuperacao",
                        tipoPacote = p.tipoPacote.name,
                        produtoId = p.produtoId,
                        precoMT = p.precoMT
                    )
                }
            }
        }

        // Desbloqueia pausa automática antiga de saldo na fila local ao arrancar
        if (filaLocal.estaPausada()) {
            val motivoFila = filaLocal.motivoPausa()
            if (motivoFila.startsWith("saldo_") || motivoFila.isBlank()) {
                SyrexLog.i("FILA", "Retomando fila pausada de sessão anterior ($motivoFila)")
                Log.i(TAG, "Retomando fila local pausada automaticamente ($motivoFila)")
                filaLocal.retomar()
            }
        }

        isRunning = true
        settings.servicoACorrer = true
        settings.motorOn = true
        if (settings.motorDesde <= 0) {
            settings.motorDesde = System.currentTimeMillis()
        }
        settings.ultimoServicoInicio = System.currentTimeMillis()
        startForeground(NOTIF_ID, construirNotificacao())

        atualizarWakeLock()
        com.meganet.syrex.intelligence.AdaptiveReceiverManager.reset()
        SyrexWorkScheduler.agendar(applicationContext)
        iniciarProcessadorFila()
        iniciarCanaisOperacao()
        restaurarPagosSeguros025()
    }

    private suspend fun retomarPedidosSeguros() {
        val pendentes = pedidos.todos().filter {
            it.status == Pedido.Status.PENDENTE &&
                it.motivo == PedidoStore.MOTIVO_RETOMAR
        }

        for (pedido in pendentes) {
            if (!isRunning) return
            while (isRunning && busy) delay(1_000L)
            if (!isRunning) return

            if (bloqueadoOperacional(pedido.tipoPacote) || deveEstarPausado() ||
                !licenseManager.temLicencaValida()) {
                SyrexLog.w("RECOVERY", "retoma adiada ref=${pedido.ref}: pausa, horário ou licença")
                continue
            }

            SyrexLog.i("RECOVERY", "retomando pedido seguro ref=${pedido.ref}")
            val json = JsonObject().apply {
                addProperty("acao", "transferir")
                addProperty("ref", pedido.ref)
                addProperty("numero", pedido.numero)
                addProperty("mb", pedido.mb)
                addProperty("sim", pedido.sim)
                addProperty("tentativa", pedido.tentativa)
                addProperty("tipoPacote", pedido.tipoPacote.name)
                addProperty("produtoId", pedido.produtoId)
                addProperty("precoMT", pedido.precoMT)
            }
            processarPedidoJson(json, origem = "recuperacao")
        }
    }

    private fun iniciarCanaisOperacao() {
        if (!isRunning) return

        if (settings.usaWebSocket()) {
            iniciarWebSocket()
        } else {
            wsEstado = "off"
            SyrexLog.i("WS", "desligado (modo=${settings.modoEntrega})")
        }
        if (settings.usaPoll()) {
            iniciarLoopPoll()
        } else {
            SyrexLog.i("POLL", "desligado (modo=${settings.modoEntrega})")
        }
        iniciarWatchdog()
        iniciarAntiTravamentoWatchdog()
        iniciarProcessadorFilaLocal()

        // v2.4 — heartbeat
        try {
            com.meganet.syrex.util.Heartbeat.start(
                applicationContext, settings, contador, pedidos, filaLocal
            )
        } catch (e: Exception) {
            Log.w(TAG, "Heartbeat.start: ${e.message}")
        }

        SyrexLog.i("SVC", "arrancado modo=${settings.modoEntrega} estado=$estadoAtual")
        Log.i(TAG, "Serviço arrancado (estado=$estadoAtual modo=${settings.modoEntrega})")
    }

    private fun pararServico() {
        Log.i(TAG, "Parar serviço pedido")
        SyrexLog.i("SVC", "parar")
        isRunning = false
        pollJob?.cancel()
        watchdogJob?.cancel()
        antiTravamentoJob?.cancel()
        filaJob?.cancel()
        filaLocalJob?.cancel()
        webSocket?.disconnect()
        webSocket = null
        wsEstado = "—"
        settings.motorOn = false
        settings.servicoACorrer = false
        settings.servicoPausado = false

        try { com.meganet.syrex.util.Heartbeat.stop() } catch (_: Exception) {}
        SyrexWorkScheduler.cancelar(applicationContext)
        com.meganet.syrex.intelligence.AdaptiveReceiverManager.reset()

        // v2.1: reset do estado em memória — evita herança suja se o serviço
        // voltar a arrancar sem ser destruído
        synchronized(this) {
            busy = false
            transferenciaEmCurso = false
            estadoAtual = "LIVRE"
            refAtual = ""
        }
        retryCounterMemoria.clear()
        ultimoMotivoMemoria.clear()
        falhasConsecutivas = 0
        backoffAtualMs = POLL_MS_SEM_WS

        libertarWakeLock()
        if (networkListenerRegistered) {
            try { NetworkGate.removeListener(networkListener) } catch (_: Exception) {}
            networkListenerRegistered = false
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ============================================================
    // BLOQUEIOS
    // ============================================================
    private fun ehPausaApenasLimiteMb(): Boolean {
        if (!settings.pausaOperacional) return false
        val m = settings.pausaOperacionalMotivo
        // 3.7 · a pausa por falhas NÃO é pausa de limite: tem de bloquear tudo,
        // senão as compras semanais/mensais continuam a bater numa operadora má.
        if (m.startsWith("falhas_")) return false
        return m == "limite_contadores" || m == "limite_operadora_ambos" || m.startsWith("limite_")
    }

    private fun bloqueadoOperacional(tipoPacote: TipoPacote? = null): Boolean {
        if (!settings.pausaOperacional) return false
        // Limite diário de transferências MB (*162#) NÃO bloqueia compras/transferências de crédito MT
        if (tipoPacote != null && tipoPacote != TipoPacote.DIARIO && ehPausaApenasLimiteMb()) {
            return false
        }
        SyrexLog.w("PAUSA", "operacional: ${settings.pausaOperacionalMotivo}")
        return true
    }

    private fun activarPausaERecusar(motivo: String, ref: String) {
        settings.activarPausaOperacional(motivo)
        SyrexLog.w("PAUSA", "ACTIVADA motivo=$motivo ref=$ref")
        settings.servicoPausado = true
        actualizarNotificacao()
    }

    // ============================================================
    // WEBSOCKET
    // ============================================================
    private fun iniciarWebSocket() {
        if (!settings.usaWebSocket()) return
        webSocket?.disconnect()
        val url = settings.botUrl
        val token = settings.tokenEfetivo()
        val deviceId = settings.deviceId
        if (url.isEmpty() || token.isEmpty() || deviceId.isEmpty()) {
            Log.w(TAG, "WS não iniciado — URL/token/device em falta")
            wsEstado = "config?"
            SyrexLog.w("WS", "config incompleta")
            return
        }
        val ws = SyrexWebSocket(
            onPedido = { pedido ->
                if (isRunning) scope.launch { onPedidoWs(pedido) }
            },
            onEstado = { st ->
                wsEstado = when (st) {
                    SyrexWebSocket.Estado.ONLINE -> "WS✓"
                    SyrexWebSocket.Estado.A_LIGAR -> "WS…"
                    SyrexWebSocket.Estado.RECONNECT -> "WS↻"
                    SyrexWebSocket.Estado.ERRO -> "WS✗"
                    SyrexWebSocket.Estado.DESLIGADO -> "—"
                }
                SyrexLog.i("WS", "estado=$wsEstado")
                com.meganet.syrex.intelligence.AdaptiveReceiverManager
                    .registarWs(st == SyrexWebSocket.Estado.ONLINE)
                actualizarNotificacao()
                if (st == SyrexWebSocket.Estado.ONLINE) {
                    // Ao (re)ligar: nada antigo executa; heartbeat imediato para o bot.
                    scope.launch {
                        filaLocal.descartarTransferenciasAntigas()
                        com.meganet.syrex.util.Heartbeat.enviarAgora(
                            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
                        )
                    }
                }
            },
            onControle = { obj ->
                if (isRunning) scope.launch { processarControle(obj) }
            },
            onVinculo = { obj ->
                // v2.1: log quando o vínculo muda (allowed=false → sem pedidos)
                val allowed = obj.getAsJsonObject("vinculo")?.get("allowed")?.asBoolean ?: false
                val motivo = obj.getAsJsonObject("vinculo")?.get("motivo")?.asString ?: ""
                if (!allowed) {
                    Log.w(TAG, "⚠️ Device sem vínculo activo — motivo=$motivo")
                    SyrexLog.w("WS", "vínculo=inactivo motivo=$motivo")
                }
            }
        )
        webSocket = ws
        ws.connect(url, token, deviceId)
        SyrexLog.i("WS", "connect device=$deviceId")
        Log.i(TAG, "WebSocket a iniciar device=$deviceId")
    }

    private suspend fun onPedidoWs(pedidoJson: JsonObject) {
        if (!isRunning) return
        if (!settings.usaWebSocket()) return
        if (!podeReceber(pedidoJson)) return
        if (paidRef(pedidoJson.str("ref"))) {
            guardarPagoAntesRemoverFila(pedidoJson)
            val paidWsRef = pedidoJson.str("ref")
            if (!refsEmExecucao.contains(paidWsRef) && paidWsRef != refAtual) filaLocal.adicionar(pedidoJson.toString())
            webSocket?.sendAck(paidWsRef)
            return
        }
        val tipoWs = TipoPacote.deTexto(
            pedidoJson.strOrNull("tipoPacote") ?: pedidoJson.strOrNull("tipo_pacote") ?: "DIARIO"
        )
        // RECEBER_PEDIDO_V1 — em pausa/horário fechado o pedido fica guardado na fila
        // local (o processador só o executa quando a pausa termina). Antes era
        // descartado sem ACK, por isso o bot reenviava em loop e o pedido perdia-se.
        if (bloqueadoOperacional(tipoWs) || deveEstarPausado()) {
            val refPausa = pedidoJson.get("ref")?.takeIf { !it.isJsonNull }?.asString ?: ""
            val guardado = filaLocal.adicionar(pedidoJson.toString())
            if (guardado && refPausa.isNotBlank()) webSocket?.sendAck(refPausa)
            SyrexLog.i(
                "FILA",
                "WS pedido em pausa guardado=${guardado} ref=$refPausa (fila=${filaLocal.tamanho()})"
            )
            Log.i(TAG, "WS pedido guardado durante pausa ref=$refPausa guardado=$guardado")
            return
        }
        licenseManager.verificarExpiracao()
        if (!licenseManager.temLicencaValida()) {
            Log.w(TAG, "WS pedido ignorado — licença inválida")
            return
        }
        if (!NetworkGate.refresh()) {
            SyrexLog.w("WS", "pedido recebido mas rede OFFLINE")
        }

        val refWsAudit = pedidoJson.get("ref")?.takeIf { !it.isJsonNull }?.asString ?: ""
        // REMOVER_PEDIDO_V1 — cancelado pelo operador: confirma ao bot para não reenviar.
        if (refWsAudit.isNotBlank() && pedidos.estaCancelado(refWsAudit)) {
            filaLocal.remover(refWsAudit)
            webSocket?.sendAck(refWsAudit)
            SyrexLog.i("FILA", "WS ignorado — pedido cancelado pelo operador: $refWsAudit")
            return
        }
        if (refWsAudit.isNotBlank()) {
            if (refsEmExecucao.contains(refWsAudit) || refWsAudit == refAtual) {
                SyrexLog.w("FILA", "WS ignorado — ref já em execução: $refWsAudit")
                Log.w(TAG, "WS ignorado (já em execução): $refWsAudit")
                // Já está em processamento neste dispositivo → ACK idempotente para evitar reenvios
                webSocket?.sendAck(refWsAudit)
                return
            }
            com.meganet.syrex.util.AuditLog.event(refWsAudit, "CRIADO", "src" to "ws")
        }

        val adicionado = filaLocal.adicionar(pedidoJson.toString())
        if (adicionado) {
            com.meganet.syrex.intelligence.AdaptiveReceiverManager
                .registarPedidoRecebido(applicationContext, "WebSocket")
            if (refWsAudit.isNotBlank()) webSocket?.sendAck(refWsAudit)
            com.meganet.syrex.util.AuditLog.event(refWsAudit, "ENFILEIRADO", "q" to filaLocal.tamanho())
            SyrexLog.i("FILA", "WS adicionou $refWsAudit (fila=${filaLocal.tamanho()})")
            val vol = pedidoJson.intVal("mb", 0)
            val tipoStr = pedidoJson.strOrNull("tipoPacote")
                ?: pedidoJson.strOrNull("tipo_pacote") ?: "DIARIO"
            val tipo = TipoPacote.deTexto(tipoStr)
            // 3.5 · uma consulta em fila não é um "pedido de X MB em fila"
            val ehConsultaFila = refWsAudit.startsWith("CONSULTA_") ||
                pedidoJson.strOrNull("acao")?.equals("consulta", ignoreCase = true) == true
            if (ehConsultaFila) {
                tts.falar(VoiceEvent.CONSULTA_EM_FILA)
            } else {
                tts.falar(VoiceEvent.PEDIDO_EM_FILA, mapOf("VOLUME" to formatarVolume(vol, tipo)))
            }
        } else if (refWsAudit.isNotBlank() && filaLocal.contem(refWsAudit)) {
            // Duplicado já guardado na fila local → ACK seguro
            webSocket?.sendAck(refWsAudit)
            SyrexLog.i("FILA", "WS duplicado já em fila (ACK enviado): $refWsAudit")
        } else {
            // Fila cheia → NÃO envia ACK para o servidor reenviar mais tarde sem perder o pedido!
            SyrexLog.w("FILA", "WS rejeitado (fila cheia — SEM ACK): $refWsAudit")
        }
    }

    // ============================================================
    // FILA DE CALLBACKS
    // ============================================================
    private fun iniciarProcessadorFila() {
        filaJob?.cancel()
        filaJob = scope.launch {
            Log.i(TAG, "Processador de fila (callbacks) iniciado")
            while (isActive && isRunning) {
                if (temCallbacksPendentes()) {
                    if (NetworkGate.refresh()) {
                        processarFila()
                    } else {
                        SyrexLog.i("CB", "pendentes=${CallbackQueue.tamanho()} aguarda rede")
                    }
                }
                // v2.3 — 10s → 3s (retry mais rápido, sobretudo quando
                // bot volta após estar offline; recupera em 3s em vez de 10s)
                delay(3_000L)
            }
        }
    }

    private suspend fun processarFila() {
        val url = settings.botUrl
        if (url.isEmpty()) return
        if (!NetworkGate.isOnline) return

        // DEVOLVER tem confirmação própria: nem HTTP 4xx nem TTL descartam a custódia.
        for ((ref, body) in CallbackQueue.devolucoes(url)) {
            if (!NetworkGate.isOnline || url != settings.botUrl) return
            if (body.str("device_id") != settings.deviceId) continue
            try {
                body.addProperty("token", settings.tokenEfetivo())
                val resp = ApiClient.get(url).transferiste(body)
                if (resp.isSuccessful && resp.body()?.get("ok")?.asBoolean == true) {
                    CallbackQueue.confirmarDevolucao(ref)
                    SyrexLog.i("DEVOLVER", "confirmado $ref")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                SyrexLog.w("DEVOLVER", "pendente $ref")
            }
        }
        val pendentes = (CallbackQueue.pendentes() + com.meganet.syrex.util.PaidOutbox.pending()).distinctBy { it.first }
        Log.i(TAG, "A processar ${pendentes.size} callbacks pendentes")
        SyrexLog.i("CB", "processar ${pendentes.size}")

        for ((ref, body) in pendentes) {
            if (pedidos.devolvido(ref)) {
                removerCallbackDuravel(ref, body)
                continue
            }
            if (!NetworkGate.isOnline) break
            try {
                val resp = withContext(Dispatchers.IO) {
                    ApiClient.get(url).transferiste(body)
                }
                if (resp.isSuccessful) {
                    removerCallbackDuravel(ref, body)
                    SyrexLog.i("CB", "enviado $ref")
                    Log.i(TAG, "✓ Callback enfileirado enviado: $ref")
                } else if (!com.meganet.syrex.util.PaidOutbox.owns(ref) && resp.code() in 400..499 && resp.code() != 408 && resp.code() != 429) {
                    removerCallbackDuravel(ref, body)
                    SyrexLog.w("CB", "$ref descartado HTTP ${resp.code()} permanente")
                    Log.w(TAG, "✗ Callback $ref descartado (HTTP ${resp.code()} permanente)")
                } else {
                    val descartado = CallbackQueue.registrarFalha(ref)
                    SyrexLog.w("CB", "$ref HTTP ${resp.code()}${if (descartado) " (descartado TTL/max)" else ""}")
                    Log.w(TAG, "✗ Callback $ref → HTTP ${resp.code()}")
                }
            } catch (e: Exception) {
                val descartado = CallbackQueue.registrarFalha(ref)
                SyrexLog.w("CB", "$ref ${e.message}${if (descartado) " (descartado TTL/max)" else ""}")
                Log.w(TAG, "✗ Callback $ref → ${e.message}")
            }
        }

        if (!temCallbacksPendentes() && busy) {
            synchronized(this) {
                if (!transferenciaEmCurso) {
                    busy = false
                    estadoAtual = "LIVRE"
                    refAtual = ""
                    Log.i(TAG, "Fila vazia — app LIVRE")
                    SyrexLog.i("SVC", "LIVRE após fila CB")
                    webSocket?.sendReady()
                }
            }
        }
        actualizarNotificacao()
    }

    // ============================================================
    // PROCESSADOR DA FILA LOCAL
    // ============================================================
    private fun iniciarProcessadorFilaLocal() {
        filaLocalJob?.cancel()
        filaLocalJob = scope.launch {
            Log.i(TAG, "Processador da fila local iniciado (tamanho=${filaLocal.tamanho()})")
            var ultimoLogBloqueioFila = 0L
            fun logBloqueioFila(motivo: String) {
                val agora = System.currentTimeMillis()
                if (!filaLocal.vazia() && agora - ultimoLogBloqueioFila >= 15_000L) {
                    ultimoLogBloqueioFila = agora
                    Log.w(TAG, "⏸ Fila local aguardando ($motivo) — pendentes=${filaLocal.tamanho()}")
                    SyrexLog.w("FILA", "aguardando: $motivo (fila=${filaLocal.tamanho()})")
                }
            }
            while (isActive && isRunning) {
                // Licença: sync periódico (throttle 5 min) + bloqueio se expirou/inativa.
                // Corre mesmo com a fila vazia — senão o device ficava a operar bloqueado.
                licenseManager.sincronizarEstado()
                licenseManager.verificarExpiracao()
                if (licenseManager.motivoBloqueio() != null) {
                    SyrexLog.w("SVC", "parar — licença bloqueada (${licenseManager.motivoBloqueio()})")
                    pararServico()
                    break
                }
                try {
                    if (busy || transferenciaEmCurso) {
                        logBloqueioFila("busy=$busy transf=$transferenciaEmCurso ref=$refAtual")
                        delay(150L)
                        continue
                    }
                    if (filaLocal.estaPausada()) {
                        logBloqueioFila("fila_pausada:${filaLocal.motivoPausa()}")
                        delay(2_000L)
                        continue
                    }
                    if (!NetworkGate.isOnline) {
                        delay(1000L)
                        continue
                    }
                    val pausaSoLimiteMb = ehPausaApenasLimiteMb()
                    if ((bloqueadoOperacional() && !pausaSoLimiteMb) || deveEstarPausado()) {
                        logBloqueioFila("pausa_op=${settings.pausaOperacionalMotivo} horario=${deveEstarPausado()}")
                        delay(3_000L)
                        continue
                    }
                    if (!licenseManager.temLicencaValida()) {
                        logBloqueioFila("licenca_invalida")
                        delay(10_000L)
                        continue
                    }

                    val agoraSync = android.os.SystemClock.elapsedRealtime()
                    val rever = if (agoraSync >= proximaRevisao) {
                        proximaRevisao = agoraSync + 3_000L
                        filaLocal.retidos().entries.firstOrNull {
                            (reverApos[it.key] ?: 0L) <= agoraSync && !filaLocal.contem(it.key)
                        }?.value
                    } else null
                    val proximoJson = rever ?: filaLocal.extrairEProcessar()
                    if (proximoJson == null) {
                        delay(250L)
                        continue
                    }

                    val ref = try {
                        JSONObject(proximoJson).optString("ref", "")
                    } catch (e: Exception) {
                        Log.e(TAG, "JSON inválido na fila — a descartar item corrompido: ${e.message}")
                        SyrexLog.e("FILA", "item corrompido removido: ${e.message}")
                        continue
                    }
                    if (ref.isBlank()) {
                        continue
                    }

                    if (!refsEmExecucao.add(ref)) {
                        Log.w(TAG, "Ref $ref já em execução — ignorado")
                        SyrexLog.w("FILA", "duplicado em execução ignorado: $ref")
                        continue
                    }

                    try {
                        guardarPagoAntesRemoverFila(com.google.gson.JsonParser().parse(proximoJson).asJsonObject)
                        Log.i(TAG, "A processar da fila: $ref (fila=${filaLocal.tamanho()})")
                        SyrexLog.i("FILA", "processar $ref")

                        val obj = com.google.gson.JsonParser().parse(proximoJson).asJsonObject
                        processarPedidoJson(obj, origem = if (rever == null) "fila_local" else "revisao_local")
                    } finally {
                        refsEmExecucao.remove(ref)
                    }

                } catch (e: CancellationException) {
                    // v2.1: NÃO tratar cancelamento como erro — propagar limpo
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Erro no processador da fila: ${e.message}", e)
                    SyrexLog.e("FILA", "erro: ${e.message}")
                    delay(3_000L)
                }
            }
            Log.i(TAG, "Processador da fila local terminado")
        }
    }

    // ============================================================
    // POLL
    // ============================================================
    private fun iniciarLoopPoll() {
        if (!settings.usaPoll()) return
        pollJob?.cancel()
        pollJob = scope.launch {
            Log.i(TAG, "Loop poll iniciado")
            SyrexLog.i("POLL", "loop iniciado")
            while (isActive && isRunning) {
                if (!settings.usaPoll()) {
                    delay(5_000L)
                    continue
                }
                if (busy) {
                    delay(2_000L)
                    continue
                }
                // v2.2 — Em pausa operacional, NÃO parar o poll.
                // Continuamos a fazer poll para receber consultas e reset.
                // O `fazerPoll` filtra: transferências são recusadas ao bot,
                // consultas/reset passam normalmente.
                if (bloqueadoOperacional()) {
                    if (!settings.servicoPausado) {
                        settings.servicoPausado = true
                        actualizarNotificacao()
                        Log.i(TAG, "Pausa operacional activa — poll continua só para consultas")
                    }
                    // NÃO `continue` — deixa o poll correr
                }
                if (deveEstarPausado()) {
                    if (!settings.servicoPausado) {
                        settings.servicoPausado = true
                        actualizarNotificacao()
                        Log.i(TAG, "Fora do horário — pausado")
                    }
                    delay(60_000L)
                    continue
                }
                if (settings.servicoPausado && !settings.pausaOperacional) {
                    settings.servicoPausado = false
                    actualizarNotificacao()
                    Log.i(TAG, "Dentro do horário — reactivado")
                }
                if (!NetworkGate.refresh()) {
                    SyrexLog.i("POLL", "skip — offline")
                    delay(8_000L)
                    continue
                }
                val tPoll = android.os.SystemClock.elapsedRealtime()
                try {
                    fazerPoll()
                    com.meganet.syrex.intelligence.AdaptiveReceiverManager.registarPollOk(
                        applicationContext,
                        android.os.SystemClock.elapsedRealtime() - tPoll
                    )
                    if (falhasConsecutivas > 0) {
                        Log.i(TAG, "Recuperado após $falhasConsecutivas falhas")
                        falhasConsecutivas = 0
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    com.meganet.syrex.intelligence.AdaptiveReceiverManager
                        .registarPollFalha(applicationContext)
                    falhasConsecutivas++
                    aplicarBackoff()
                    SyrexLog.w("POLL", "falha $falhasConsecutivas: ${e.message}")
                    Log.w(TAG, "Poll falhou ($falhasConsecutivas): ${e.message}")
                }
                val intervalo = if (webSocket?.isOnline == true && settings.usaWebSocket()) {
                    POLL_MS_COM_WS
                } else {
                    if (falhasConsecutivas > 0) backoffAtualMs else {
                        (settings.pollIntervaloSeg * 1000L).coerceIn(8_000L, 120_000L)
                    }
                }
                delay(intervalo)
            }
            Log.i(TAG, "Loop poll terminado")
        }
    }

    private fun aplicarBackoff() {
        backoffAtualMs = when (falhasConsecutivas) {
            1 -> 15_000L
            2 -> 30_000L
            3 -> 60_000L
            4 -> 120_000L
            else -> 300_000L
        }
    }

    private suspend fun fazerPoll() {
        val url = settings.botUrl
        if (url.isEmpty()) return

        // Licença: sincroniza com o SYNTRA antes de bloquear (nunca bloqueia por rede).
        licenseManager.sincronizarEstado()
        licenseManager.verificarExpiracao()
        if (licenseManager.motivoBloqueio() != null) {
            Log.w(TAG, "Licença bloqueada — serviço a parar")
            SyrexLog.w("SVC", "parar — licença bloqueada (${licenseManager.motivoBloqueio()})")
            settings.servicoPausado = true
            actualizarNotificacao()
            pararServico()
            throw Exception("LICENCA_BLOQUEADA")
        }
        if (!licenseManager.temLicencaValida()) {
            Log.w(TAG, "Licença inválida — poll abortado")
            settings.servicoPausado = true
            actualizarNotificacao()
            delay(60_000L)
            return
        }
        // EXECUÇÃO SEGURA V1 — com WS configurado, o poll não recebe trabalho
        // enquanto o WS estiver fechado (o bot considera o telefone offline).
        // Fase 2: a regra vive no gestor adaptativo de canais (mesmo resultado).
        if (!com.meganet.syrex.intelligence.AdaptiveReceiverManager
                .pollPodeReceber(settings.usaWebSocket(), webSocket?.isOnline == true)
        ) {
            SyrexLog.i("POLL", "skip — WS fechado (sem poll de pedidos)")
            return
        }
        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("device_id", settings.deviceId)
        }
        val resp = withContext(Dispatchers.IO) {
            ApiClient.get(url).next(body)
        }
        if (resp.code() == 401) {
            if (settings.godModeAtivo) {
                Log.w(TAG, "401 do bot (ignorado — Modo Deus)")
                return
            }
            val errorBody = resp.errorBody()?.string() ?: ""
            Log.w(TAG, "401 do bot: $errorBody")
            settings.licencaEstado = Licenca.Estado.EXPIRADA.name
            settings.servicoPausado = true
            actualizarNotificacao()
            throw Exception("LICENCA_EXPIRADA")
        }
        if (!resp.isSuccessful) throw Exception("HTTP ${resp.code()}")
        val responseBody = resp.body() ?: return

        val emVoo = responseBody.get("em_voo")
        if (emVoo != null && !emVoo.isJsonNull) {
            val refEmVoo = emVoo.asString
            val existente = pedidos.porRef(refEmVoo)

            val isEstadoFinalEmVoo = existente != null && (
                existente.status == Pedido.Status.OK ||
                existente.status == Pedido.Status.ERRO ||
                existente.status == Pedido.Status.LIMITE ||
                existente.status == Pedido.Status.INDETERMINADO
            )
            if (isEstadoFinalEmVoo && existente != null && !refsEmExecucao.contains(refEmVoo)) {
                Log.w(TAG, "⚠️ Poll retornou em_voo=$refEmVoo, mas já temos resultado final local (${existente.status}). A forçar callback...")
                SyrexLog.w("RECOVERY", "forçar callback em_voo=$refEmVoo status_local=${existente.status}")

                val r = transferResultDeExistente(existente)
                val reqCallback = TransferRequest(
                    ref = existente.ref,
                    numero = existente.numero,
                    mb = existente.mb,
                    preferredSim = existente.sim,
                    tentativa = existente.tentativa,
                    tipoPacote = existente.tipoPacote,
                    produtoId = existente.produtoId,
                    precoMT = existente.precoMT
                )
                scope.launch { enviarCallbackComFila(reqCallback, r) }
            } else {
                Log.d(TAG, "Poll: em_voo=$refEmVoo (aguardando resolução ou em processamento)")
            }
            return
        }

        val elemento = responseBody.get("pedido") ?: return
        if (elemento.isJsonNull) return

        val pedidoObj = elemento.asJsonObject
        if (!podeReceber(pedidoObj)) return
        guardarPagoAntesRemoverFila(pedidoObj)
        val refPoll = pedidoObj.get("ref")?.takeIf { !it.isJsonNull }?.asString ?: ""
        if (refPoll.isNotBlank() && pedidos.estaCancelado(refPoll)) {
            filaLocal.remover(refPoll)
            SyrexLog.i("POLL", "ignorado — pedido cancelado pelo operador: $refPoll")
            return
        }
        if (refPoll.isNotBlank() && (refsEmExecucao.contains(refPoll) || refPoll == refAtual)) {
            SyrexLog.w("POLL", "ignorado — ref já em execução: $refPoll")
            return
        }
        SyrexLog.i("POLL", "pedido ref=$refPoll")
        val adicionado = filaLocal.adicionar(pedidoObj.toString())
        if (adicionado) {
            com.meganet.syrex.intelligence.AdaptiveReceiverManager
                .registarPedidoRecebido(applicationContext, "HTTP polling")
            SyrexLog.i("FILA", "Poll adicionou ${pedidoObj.get("ref")?.asString} (fila=${filaLocal.tamanho()})")
        } else {
            SyrexLog.w("FILA", "Poll duplicado/fila cheia: ${pedidoObj.get("ref")?.asString}")
        }
    }

    // ============================================================
    // PIPELINE PEDIDO
    // ============================================================
    private val decisaoUssd = kotlinx.coroutines.sync.Mutex()

    private class EmEspera : Exception()
    private class Recusado : Exception()
    private val reverApos = mutableMapOf<String, Long>()
    private var proximaRevisao = 0L
    // Só acedido dentro de decisaoUssd. Nunca persistir/reutilizar uma janela de início.
    private var iniciarAte = 0L

    private fun identificar(ref: String, body: JsonObject) {
        pedidos.atribuicao(ref)?.let { body.addProperty("assignment_id", it) }
        pedidos.execucao(ref)?.let { body.addProperty("execution_id", it) }
    }

    private fun podeReceber(obj: JsonObject): Boolean {
        val ref = obj.str("ref")
        if (!pedidos.devolvido(ref)) return true
        val id = Autorizacao.texto(obj, "assignment_id")
        return id.isNotBlank() && id != pedidos.atribuicao(ref)
    }

    private suspend fun consultarBot(obj: JsonObject, sim: String? = null, parte: Int = 1,
        volume: Int = obj.intVal("mb"), partes: Int = 1) {
        iniciarAte = 0L
        val ref = obj.str("ref")
        val url = settings.botUrl
        if (!isRunning || !NetworkGate.refresh() || url.isBlank()) throw EmEspera()
        if (pedidos.estaCancelado(ref)) throw Recusado()
        if (pedidos.execucao(ref) != null && parte == 1) throw EmEspera()
        if (CallbackQueue.devolucoes(url).any { it.first == ref }) throw EmEspera()
        val id = Autorizacao.texto(obj, "assignment_id").ifBlank { pedidos.atribuicao(ref).orEmpty() }
        val req = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("device_id", settings.deviceId)
            addProperty("ref", ref)
            addProperty("request_id", java.util.UUID.randomUUID().toString())
            addProperty("fase", if (sim == null) "CONSULTAR" else "INICIAR")
            if (id.isNotBlank()) addProperty("assignment_id", id)
            addProperty("numero", obj.str("numero"))
            addProperty("mb", obj.intVal("mb"))
            addProperty("tipoPacote", obj.str("tipoPacote", obj.str("tipo_pacote", "DIARIO")))
            addProperty("produtoId", obj.str("produtoId", obj.str("produto_id")))
            addProperty("precoMT", obj.intVal("precoMT", obj.intVal("preco_mt")))
            addProperty("tentativa", obj.intVal("tentativa", 1))
            if (sim != null) {
                addProperty("sim", sim)
                addProperty("parte", parte)
                addProperty("partes", partes)
                addProperty("mb_parte", volume)
                if (parte > 1) addProperty("execution_id", pedidos.execucao(ref) ?: throw EmEspera())
            }
        }
        val inicio = android.os.SystemClock.elapsedRealtime()
        val resp = try {
            withTimeoutOrNull(6000L) { ApiClient.get(url).autorizar(req) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        if (resp == null || !resp.isSuccessful || url != settings.botUrl || !isRunning || !NetworkGate.refresh()) throw EmEspera()
        val json = resp.body() ?: throw EmEspera()
        val decisao = Autorizacao.decidir(req, json, android.os.SystemClock.elapsedRealtime() - inicio)
        if (pedidos.estaCancelado(ref)) throw Recusado()
        when (decisao) {
            Autorizacao.Decisao.AGUARDAR -> throw EmEspera()
            Autorizacao.Decisao.DESCARTAR -> throw Recusado()
            Autorizacao.Decisao.PREPARAR -> {
                val atribuicao = Autorizacao.texto(json, "assignment_id")
                if (pedidos.devolvido(ref) && (json.get("reatribuir") != com.google.gson.JsonPrimitive(true) ||
                    !obj.has("assignment_id"))) throw Recusado()
                if (!pedidos.vincular(ref, atribuicao)) throw Recusado()
                obj.addProperty("assignment_id", atribuicao)
            }
            Autorizacao.Decisao.EXECUTAR -> {
                if (!licenseManager.temLicencaValida() || settings.servicoPausado || filaLocal.estaPausada()) throw EmEspera()
                if (parte == 1 && !pedidos.registarExecucao(ref, Autorizacao.texto(json, "execution_id"))) throw EmEspera()
                iniciarAte = inicio + json.get("validade_segundos").asLong * 1000L
            }
        }
    }

    private suspend fun processarPedidoJson(pedidoJson: JsonObject, origem: String) {
        decisaoUssd.withLock {
            val ref = pedidoJson.str("ref")
            if (!pedidoJson.str("acao").equals("transferir", true) || ref.isBlank()) {
                processarPedidoSerial(pedidoJson, origem)
                return@withLock
            }
            val fonte = if (origem == "revisao_local") pedidoJson.str("_origemLocal", "fila_local") else origem
            pedidoJson.addProperty("_origemLocal", fonte)
            filaLocal.reter(ref, pedidoJson.toString())
            try {
                if (!podeReceber(pedidoJson)) throw Recusado()
                val anterior = pedidos.porRef(ref)
                // Resultados locais já finais só precisam de callback, nunca de nova autorização.
                if (anterior != null && anterior.status in setOf(Pedido.Status.OK, Pedido.Status.INDETERMINADO,
                        Pedido.Status.ERRO, Pedido.Status.LIMITE) && pedidos.execucao(ref) != null) {
                    enviarCallbackComFila(TransferRequest(ref, anterior.numero, anterior.mb, anterior.sim,
                        anterior.tentativa, anterior.tipoPacote, anterior.produtoId, anterior.precoMT),
                        transferResultDeExistente(anterior))
                    filaLocal.libertar(ref)
                    return@withLock
                }
                if (anterior?.status == Pedido.Status.OK || anterior?.status == Pedido.Status.INDETERMINADO) {
                    throw Recusado()
                }
                consultarBot(pedidoJson)
                processarPedidoSerial(pedidoJson, fonte)
            } catch (_: EmEspera) {
                filaLocal.reter(ref, pedidoJson.toString())
                reverApos[ref] = android.os.SystemClock.elapsedRealtime() + 60_000L
                SyrexLog.i("SYNC", "$ref aguarda autorização do bot — sem novo USSD")
                return@withLock
            } catch (_: Recusado) {
                pedidos.retirarSeSeguro(ref)
                SyrexLog.i("SYNC", "$ref sem autorização — retirado da fila executável")
            }
            reverApos.remove(ref)
            filaLocal.libertar(ref)
        }
    }

    private suspend fun processarPedidoSerial(pedidoJson: JsonObject, origem: String) {
        val acao = pedidoJson.str("acao").lowercase()
        if (acao.isBlank()) return
        val refLog = pedidoJson.str("ref")
        if (pedidos.devolvido(refLog)) return
        // REMOVER_PEDIDO_V1 — nunca executar um pedido removido/cancelado pelo operador.
        if (refLog.isNotBlank() && pedidos.estaCancelado(refLog)) {
            SyrexLog.i("JOB", "ignorado — cancelado pelo operador: $refLog")
            Log.i(TAG, "Pedido cancelado ignorado ($origem): $refLog")
            return
        }
        Log.i(TAG, "Pedido ($origem) acao=$acao ref=$refLog")
        SyrexLog.i("JOB", "($origem) $acao $refLog")

        if (acao == "reset_contadores") {
            val pin = pedidoJson.str("pin")
            if (pin == settings.pinReset) {
                contador.resetManual()
                settings.limparPausaOperacional()
                settings.servicoPausado = false
                filaLocal.retomar()
                SyrexLog.i("PAUSA", "limpa por reset remoto")
                Log.i(TAG, "Reset remoto executado")
            }
            return
        }

        if (acao == "consulta" || refLog.startsWith("CONSULTA_")) {
            tratarConsulta(pedidoJson)
            return
        }

        if (acao != "transferir") return

        val ref = pedidoJson.strOrNull("ref")?.takeIf { it.isNotBlank() } ?: return
        val numero = pedidoJson.str("numero")
        val mb = pedidoJson.intVal("mb", 0)
        val simPreferido = pedidoJson.str("sim", "1").ifBlank { "1" }
        val tentativa = pedidoJson.intVal("tentativa", 1).coerceAtLeast(1)

        val tipoPacoteStr = pedidoJson.strOrNull("tipoPacote")
            ?: pedidoJson.strOrNull("tipo_pacote") ?: "DIARIO"
        val tipoPacote = TipoPacote.deTexto(tipoPacoteStr)
        val produtoId = pedidoJson.strOrNull("produtoId")
            ?: pedidoJson.strOrNull("produto_id") ?: ""
        val precoMT = pedidoJson.intVal("precoMT", pedidoJson.intVal("preco_mt", 0))

        if (bloqueadoOperacional(tipoPacote)) {
            SyrexLog.w("JOB", "recusado — pausa operacional (${settings.pausaOperacionalMotivo}) tipo=$tipoPacote")
            if (tipoPacote == TipoPacote.DIARIO && ehPausaApenasLimiteMb()) {
                if (devolverPedidoAoBot(pedidoJson, simPreferido, "limite_contadores")) return
                // Guarda em AGUARDA_LIMITE (retomado automaticamente às 00:00 pelo watchdog — sem loop na fila!)
                val pEspera = Pedido(
                    ref = ref, numero = numero, mb = mb, sim = simPreferido,
                    tentativa = tentativa, status = Pedido.Status.AGUARDA_LIMITE,
                    tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                )
                pedidos.preparar(pEspera)
                enviarCallbackLimite(
                    ref, numero, mb, tentativa,
                    settings.pausaOperacionalMotivo.ifBlank { "limite_contadores" }
                )
                return
            }
            try {
                val p = pedidos.porRef(ref)
                if (p != null) {
                    pedidos.actualizarStatus(ref, Pedido.Status.PENDENTE, "aguarda_pausa_${settings.pausaOperacionalMotivo}")
                }
                filaLocal.adicionar(pedidoJson.toString())
                SyrexLog.i("FILA", "re-enfileirado por pausa $ref")
            } catch (e: Exception) {
                Log.w(TAG, "re-enfileirar pausa: ${e.message}")
                SyrexLog.w("FILA", "re-enfileirar pausa: ${e.message}")
            }
            return
        }

        val isReentrega = pedidoJson.boolVal("reentrega", false)
        // 3.5 · aqui a acção é sempre "transferir" (a consulta é desviada antes),
        // portanto esta fala passa a ser só para envios — que é o que ela diz.
        tts.falar(VoiceEvent.PEDIDO_RECEBIDO, mapOf("VOLUME" to formatarVolume(mb, tipoPacote)))
        val existente = pedidos.porRef(ref)
        if (existente != null) {
            val jaHouveEnvioParcial = existente.motivo.startsWith("parcial_") ||
                existente.motivo.startsWith("mb_reduzido_")
            val tentativaRef = maxOf(existente.tentativa, existente.tentativas)
            val paidSafeResume = paidRef(ref) && tentativa == 1 && existente.tentativa == 1 &&
                ((origem == "retomada_credito" && existente.status == Pedido.Status.AGUARDA_CREDITO) ||
                 (existente.status == Pedido.Status.PENDENTE && (existente.motivo in setOf(PedidoStore.MOTIVO_RETOMAR, "reset_diario") || existente.motivo.startsWith("aguarda_pausa_"))))
            val podeProcessar = if (jaHouveEnvioParcial) {
                false
            } else {
                // SKYBYTE_SIM1_DURABLE_RESUME_V1
                (paidSafeResume || (origem == "retomada_credito" && com.meganet.syrex.util.TenantSim1Policy.isControlled(ref) &&
                    existente.status == Pedido.Status.AGUARDA_CREDITO && tentativa == 1 &&
                    existente.tentativa == 1 && tentativaRef == 1) ||
                    (origem == "retomada_credito" && !paidRef(ref) &&
                        !com.meganet.syrex.util.TenantSim1Policy.isControlled(ref) &&
                        existente.status == Pedido.Status.AGUARDA_CREDITO && tentativa == existente.tentativa) ||
                    RetryPolicy.podeProcessarRetry(existente.status, tentativaRef, tentativa))
            }
            if (!podeProcessar) {
                val isEstadoFinal = existente.status == Pedido.Status.OK ||
                    existente.status == Pedido.Status.ERRO ||
                    existente.status == Pedido.Status.LIMITE ||
                    existente.status == Pedido.Status.INDETERMINADO

                if (isEstadoFinal) {
                    val tagAcao = if (isReentrega) "reentrega" else "duplicado_estado_final"
                    Log.w(TAG, "🔄 Pedido $tagAcao ref=$ref status=${existente.status}. A reenviar callback real (SEM reexecutar USSD)!")
                    SyrexLog.w("RECOVERY", "callback forçado ($tagAcao) ref=$ref status=${existente.status}")
                    try {
                        val r = transferResultDeExistente(existente)
                        val reqCallback = TransferRequest(
                            ref = existente.ref,
                            numero = existente.numero,
                            mb = existente.mb,
                            preferredSim = existente.sim,
                            tentativa = existente.tentativa,
                            tipoPacote = existente.tipoPacote,
                            produtoId = existente.produtoId,
                            precoMT = existente.precoMT
                        )
                        scope.launch { enviarCallbackComFila(reqCallback, r) }
                    } catch (e: Exception) {
                        Log.w(TAG, "forçar callback: " + e.message)
                    }
                } else {
                    SyrexLog.w("RECOVERY",
                        "pedido IGNORADO ref=$ref status=${existente.status} " +
                        "tentativaJson=$tentativa tentativaStore=$tentativaRef")
                    Log.w(TAG,
                        "Pedido IGNORADO: ref=$ref status=${existente.status} " +
                        "tentativaJson=$tentativa tentativaStore=$tentativaRef")
                }
                return
            }
        }

        if (paidRef(ref)) {
            processarPago025(ref,numero,mb,tentativa,tipoPacote,produtoId,precoMT,isReentrega,pedidoJson)
            return
        }
        // SKYBYTE_SIM1_CONTROLLED_V1 — sem fallback SIM2, sem split, sem preconsulta.
        if (com.meganet.syrex.util.TenantSim1Policy.isControlled(ref)) {
            val tenantRefusal = com.meganet.syrex.util.TenantSim1Policy.refusal(
                ref, simPreferido, tipoPacote.name, mb,
                transferEngine.balanceStore().get("1").mb,
                contador.countSim1(), contador.limiteSim1(), tentativa, isReentrega
            )
            // SKYBYTE_SIM1_CREDIT_WAIT_V1 — guardar no telefone antes do callback; sem USSD.
            if ((tenantRefusal == "cache_sim1_insuficiente" || tenantRefusal == "limite_sim1") &&
                devolverPedidoAoBot(pedidoJson, "1", tenantRefusal)) return
            if (tenantRefusal == "cache_sim1_insuficiente") {
                pedidos.preparar(Pedido(
                    ref = ref, numero = numero, mb = mb, sim = "1", tentativa = 1,
                    status = Pedido.Status.AGUARDA_CREDITO, tipoPacote = TipoPacote.DIARIO
                ))
                val tenantWaitBody = JsonObject().apply {
                    addProperty("token", settings.tokenEfetivo())
                    addProperty("device_id", settings.deviceId)
                    addProperty("ref", ref)
                    addProperty("status", "AGUARDA_CREDITO")
                    addProperty("estado", "SALDO_INSUFICIENTE_MB")
                    addProperty("erro_motivo", "mb_insuficiente")
                    addProperty("motivo_humano", "Saldo MB insuficiente na SIM1; pedido guardado no telefone")
                    addProperty("sim", "1")
                    addProperty("numero", numero)
                    addProperty("mb", mb)
                    addProperty("tentativa", 1)
                    addProperty("saldo_sim1", transferEngine.balanceStore().get("1").mb ?: -1)
                }
                enfileirarCallbackDuravel(ref, tenantWaitBody)
                filaLocal.pausar("saldo_mb_insuficiente_sim1")
                actualizarNotificacao()
                if (NetworkGate.refresh()) {
                    try {
                        val tenantWaitResp = withContext(Dispatchers.IO) {
                            ApiClient.get(settings.botUrl).transferiste(tenantWaitBody)
                        }
                        if (tenantWaitResp.isSuccessful) removerCallbackDuravel(ref, tenantWaitBody)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e
                    } catch (_: Exception) { /* Callback persistido; não repetir USSD. */ }
                }
                return
            }
            if (tenantRefusal != null) {
                enviarCallbackErro(ref, numero, mb, tentativa,
                    status = "ERRO", estado = "FALHA", motivo = tenantRefusal)
                return
            }
            val tenantPedido = Pedido(
                ref = ref, numero = numero, mb = mb, sim = "1",
                tentativa = 1, status = Pedido.Status.INICIANDO,
                tipoPacote = TipoPacote.DIARIO
            )
            consultarBot(pedidoJson, "1")
            pedidos.preparar(tenantPedido)
            synchronized(this) {
                busy = true
                estadoAtual = "OCUPADO SIM1 ref=$ref"
                refAtual = ref
            }
            actualizarNotificacao()
            executarTransferencia(
                TransferRequest(ref = ref, numero = numero, mb = mb,
                    preferredSim = "1", tentativa = 1, tipoPacote = TipoPacote.DIARIO),
                pedidoJsonOrigem = pedidoJson
            )
            return
        }
        // SKYBYTE_SIM1_CONTROLLED_V1_END

        val ehCompra = tipoPacote == TipoPacote.SEMANAL || tipoPacote == TipoPacote.MENSAL
        val ehTransferMt = tipoPacote == TipoPacote.TRANSFER_MT
        val valorNecessario = if (ehTransferMt) mb.toFloat() else precoMT.toFloat()
        val balanceStore = transferEngine.balanceStore()
        val simEscolhido: String

        if (ehCompra || ehTransferMt) {
            val outroSim = if (simPreferido == "2") "1" else "2"
            val saldoPref = balanceStore.get(simPreferido).mt ?: 0f
            val saldoOutro = balanceStore.get(outroSim).mt ?: 0f
            val saldoMax = maxOf(saldoPref, saldoOutro)

            Log.i(TAG,
                "💳 Compra $tipoPacote — MT pref(SIM$simPreferido)=$saldoPref " +
                    "outro(SIM$outroSim)=$saldoOutro precisa=$valorNecessario")
            SyrexLog.i("CREDITO",
                "verificacao sim${simPreferido}=$saldoPref sim${outroSim}=$saldoOutro " +
                    "precisa=$valorNecessario ref=$ref")

            if (valorNecessario > 0 && saldoPref < valorNecessario && saldoOutro < valorNecessario) {
                if (devolverPedidoAoBot(pedidoJson, simPreferido, "mt_insuficiente")) return
                Log.w(TAG,
                    "💳 Sem crédito MT em NENHUM SIM (pref=$saldoPref, outro=$saldoOutro) " +
                        "< ${valorNecessario}MT — guarda em espera")
                SyrexLog.w("CREDITO",
                    "insuficiente_ambos sim${simPreferido}=$saldoPref sim${outroSim}=$saldoOutro " +
                        "precisa=$valorNecessario ref=$ref")

                val pEspera = Pedido(
                    ref = ref, numero = numero, mb = mb, sim = simPreferido,
                    tentativa = tentativa, status = Pedido.Status.AGUARDA_CREDITO,
                    tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                )
                pedidos.preparar(pEspera)
                tts.falar(VoiceEvent.AGUARDA_CREDITO)

                val body = JsonObject().apply {
                    addProperty("token", settings.tokenEfetivo())
                    addProperty("ref", ref)
                    addProperty("status", "AGUARDA_CREDITO")
                    addProperty("estado", "SEM_CREDITO_MT")
                    addProperty("sim", simPreferido)
                    addProperty("numero", numero)
                    addProperty("mb", mb)
                    addProperty("tentativa", tentativa)
                    addProperty("erro_motivo", PedidoStore.MOTIVO_SEM_CREDITO)
                    addProperty("device_id", settings.deviceId)
                    addProperty("count_sim1", contador.countSim1())
                    addProperty("count_sim2", contador.countSim2())
                    addProperty("valorNecessario", valorNecessario)
                    val saldoRealSim1 = balanceStore.get("1").mt ?: 0f
                    val saldoRealSim2 = balanceStore.get("2").mt ?: 0f
                    addProperty("saldo_mt", saldoMax.toDouble())
                    addProperty("saldo_mt_sim1", saldoRealSim1.toDouble())
                    addProperty("saldo_mt_sim2", saldoRealSim2.toDouble())
                    addProperty("saldo_mt_sim_preferido", simPreferido)
                    addProperty("timestamp", System.currentTimeMillis() / 1000)
                    addProperty("tipoPacote", tipoPacote.name)
                    addProperty("produtoId", produtoId)
                }
                enfileirarCallbackDuravel(ref, body)
                if (NetworkGate.refresh()) {
                    try {
                        val resp = withContext(Dispatchers.IO) {
                            ApiClient.get(settings.botUrl).transferiste(body)
                        }
                        if (resp.isSuccessful) {
                            removerCallbackDuravel(ref, body)
                            SyrexLog.i("CB", "AGUARDA_CREDITO enviado $ref")
                        } else {
                            SyrexLog.w("CB", "AGUARDA_CREDITO HTTP ${resp.code()} — fica na fila $ref")
                        }
                    } catch (_: Exception) {
                        SyrexLog.w("CB", "AGUARDA_CREDITO fica na fila $ref")
                    }
                }
                actualizarNotificacao()
                return
            }

            simEscolhido = when {
                saldoPref >= valorNecessario -> simPreferido
                saldoOutro >= valorNecessario -> outroSim
                else -> simPreferido
            }

            if (simEscolhido != simPreferido) {
                Log.i(TAG,
                    "💳 SIM$simPreferido sem MT ($saldoPref < $valorNecessario) → " +
                        "fallback para SIM$outroSim ($saldoOutro MT)")
                SyrexLog.i("CREDITO",
                    "fallback_sim sim=$simEscolhido motivo=mt_insuficiente_preferido " +
                        "pref=$saldoPref outro=$saldoOutro precisa=$valorNecessario ref=$ref")
            } else {
                Log.i(TAG, "🛒 Compra $tipoPacote → SIM$simEscolhido (MT=$saldoPref ≥ $valorNecessario)")
            }
            SyrexLog.i("JOB", "compra $tipoPacote → SIM$simEscolhido")
        } else {
            // ═══════════════════════════════════════════════════════════
            // CACHE-FIRST: NÃO consultar *100# antes de enviar
            // Confia no cache local para envio simples e split (evita popups e falhas)
            // ═══════════════════════════════════════════════════════════

            // ═══════════════════════════════════════════════════════════
            // v3.0 — Planear DIARIO com SplitPlanner (repartição MB)
            // ═══════════════════════════════════════════════════════════
            val cap1 = contador.buildCapabilities("1", balanceStore)
            val cap2 = contador.buildCapabilities("2", balanceStore)
            val plano = SplitPlanner.planejarDiario(mb, cap1, cap2, simPreferido)

            Log.i(TAG, "📋 Plano DIARIO mb=$mb → " + plano::class.simpleName +
                " | SIM1: " + cap1.contador + "/" + cap1.limite + " mb=" + cap1.mb +
                " | SIM2: " + cap2.contador + "/" + cap2.limite + " mb=" + cap2.mb)
            SyrexLog.i("SPLIT", "plano=" + plano::class.simpleName + " ref=" + ref)

            when (plano) {
                is SplitPlanner.Plan.Single -> {
                    // Prossegue para baixo com o SIM escolhido pelo plano
                    // (o bloco abaixo reavalia com escolherSimComSaldo,
                    //  mas como o plano já validou, não haverá surpresas)
                }
                is SplitPlanner.Plan.Split -> {
                    Log.i(TAG, "🔀 Repartição decidida: " +
                        plano.parts.joinToString(", ") { it.sim + "=" + it.mb + "MB" })
                    SyrexLog.i("SPLIT",
                        "repartir ref=" + ref + " " +
                        plano.parts.joinToString(",") { "SIM" + it.sim + "=" + it.mb + "MB" })

                    executarSplit(ref, numero, mb, tentativa, tipoPacote, produtoId,
                        precoMT, plano.parts, pedidoJson)
                    return
                }
                is SplitPlanner.Plan.Queue -> {
                    if (devolverPedidoAoBot(pedidoJson, simPreferido, "limite_contadores")) return
                    Log.w(TAG, "⏸ Aguarda limite: " + plano.motivo + " ref=" + ref)
                    SyrexLog.w("LIMITE", "ref=" + ref + " → AGUARDA_LIMITE (" + plano.motivo + ")")

                    // Guarda no store como AGUARDA_LIMITE (retomado no reset diário sem loop infinito)
                    val pEspera = Pedido(
                        ref = ref, numero = numero, mb = mb, sim = simPreferido,
                        tentativa = tentativa, status = Pedido.Status.AGUARDA_LIMITE,
                        tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                    )
                    pedidos.preparar(pEspera)
                    enviarCallbackLimite(ref, numero, mb, tentativa, plano.motivo)
                    return
                }
                is SplitPlanner.Plan.AguardaCredito -> {
                    if (devolverPedidoAoBot(pedidoJson, simPreferido, "mb_insuficiente")) return
                    // 3.8 · A1 — faltava saldo: NÃO seguir para o USSD. O pedido
                    // fica guardado como AGUARDA_CREDITO e volta sozinho quando
                    // o saldo aparecer (SMS, *100# ou carregamento manual).
                    val faltam = plano.faltamMb.coerceAtLeast(0)
                    Log.w(TAG, "💳 Aguarda crédito: faltam " + faltam + "MB ref=" + ref)
                    SyrexLog.w("CREDITO", "aguarda ref=" + ref + " faltam=" + faltam +
                        " sim1=" + (cap1.mb ?: -1) + " sim2=" + (cap2.mb ?: -1))

                    pedidos.preparar(Pedido(
                        ref = ref, numero = numero, mb = mb, sim = simPreferido,
                        tentativa = tentativa, status = Pedido.Status.AGUARDA_CREDITO,
                        tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                    ))

                    val corpoCredito = JsonObject().apply {
                        addProperty("token", settings.tokenEfetivo())
                        addProperty("device_id", settings.deviceId)
                        addProperty("ref", ref)
                        addProperty("status", "AGUARDA_CREDITO")
                        addProperty("estado", "SALDO_INSUFICIENTE_MB")
                        addProperty("erro_motivo", "mb_insuficiente")
                        addProperty("motivo_humano",
                            "Faltam " + faltam + " MB para completar este pedido; " +
                            "guardado no telefone e retomado quando houver saldo")
                        addProperty("faltam_mb", faltam)
                        addProperty("numero", numero)
                        addProperty("mb", mb)
                        addProperty("sim", simPreferido)
                        addProperty("tentativa", tentativa)
                        addProperty("saldo_sim1", cap1.mb ?: -1)
                        addProperty("saldo_sim2", cap2.mb ?: -1)
                        addProperty("timestamp", System.currentTimeMillis() / 1000)
                    }
                    enfileirarCallbackDuravel(ref, corpoCredito)
                    tts.falar(VoiceEvent.AGUARDA_CREDITO)
                    actualizarNotificacao()
                    return
                }
                is SplitPlanner.Plan.Compra -> { /* não usado em DIARIO */ }
                is SplitPlanner.Plan.AguardaMt -> { /* não usado em DIARIO */ }
            }

            // Fallback: escolherSimComSaldo usando cache local
            val escolha = contador.escolherSimComSaldo(simPreferido, mb, balanceStore)
            val cacheVazioParaEnviar = (cap1.mb == null && cap2.mb == null) &&
                escolha.motivo == MotivoSim.SALDO_INSUFICIENTE &&
                contador.algumDisponivel()

            if (cacheVazioParaEnviar) {
                val simFallback = if (contador.podeTransferir(simPreferido)) simPreferido
                else if (simPreferido == "2") "1" else "2"
                Log.w(TAG, "Cache MB vazio (SIM1=null SIM2=null) — enviando direto por SIM$simFallback sem *100#")
                SyrexLog.w("CACHE", "cache vazio — envio direto SIM$simFallback ref=$ref")
                simEscolhido = simFallback
            } else {
                when (escolha.motivo) {
                    MotivoSim.LIMITE_CONTADORES -> {
                        if (devolverPedidoAoBot(pedidoJson, simPreferido, "limite_contadores")) return
                        Log.w(TAG, "Limite atingido — $ref marcado AGUARDA_LIMITE")
                        SyrexLog.w("LIMITE", "ref=" + ref + " AGUARDA_LIMITE (limite_contadores)")

                        val pEspera = Pedido(
                            ref = ref, numero = numero, mb = mb, sim = simPreferido,
                            tentativa = tentativa, status = Pedido.Status.AGUARDA_LIMITE,
                            tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                        )
                        pedidos.preparar(pEspera)
                        enviarCallbackLimite(ref, numero, mb, tentativa, "limite_contadores")
                        return
                    }
                    MotivoSim.SALDO_INSUFICIENTE -> {
                        if (devolverPedidoAoBot(pedidoJson, simPreferido, "mb_insuficiente")) return
                        val s1 = balanceStore.get("1").mb
                        val s2 = balanceStore.get("2").mb
                        Log.w(TAG, "Saldo insuficiente — pedido $ref (SIM1=$s1 SIM2=$s2)")
                        SyrexLog.w("CREDITO", "mb_insuficiente ref=$ref sim1=$s1 sim2=$s2")

                        tts.falar(VoiceEvent.SALDO_INSUFICIENTE,
                            mapOf("X" to (s1?.toString() ?: "?"), "Y" to (s2?.toString() ?: "?")))

                        val pEspera = Pedido(
                            ref = ref, numero = numero, mb = mb, sim = simPreferido,
                            tentativa = tentativa, status = Pedido.Status.AGUARDA_CREDITO,
                            tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                        )
                        pedidos.preparar(pEspera)

                        val body = JsonObject().apply {
                            addProperty("token", settings.tokenEfetivo())
                            addProperty("ref", ref)
                            addProperty("status", "AGUARDA_CREDITO")
                            addProperty("estado", "SALDO_INSUFICIENTE_MB")
                            addProperty("sim", simPreferido)
                            addProperty("numero", numero)
                            addProperty("mb", mb)
                            addProperty("tentativa", tentativa)
                            addProperty("erro_motivo", "mb_insuficiente")
                            addProperty("device_id", settings.deviceId)
                            addProperty("count_sim1", contador.countSim1())
                            addProperty("count_sim2", contador.countSim2())
                            addProperty("saldo_sim1", s1 ?: -1)
                            addProperty("saldo_sim2", s2 ?: -1)
                            addProperty("timestamp", System.currentTimeMillis() / 1000)
                            addProperty("tipoPacote", tipoPacote.name)
                            addProperty("produtoId", produtoId)
                        }

                        enfileirarCallbackDuravel(ref, body)
                        if (NetworkGate.refresh()) {
                            try {
                                val resp = withContext(Dispatchers.IO) {
                                    ApiClient.get(settings.botUrl).transferiste(body)
                                }
                                if (resp.isSuccessful) {
                                    removerCallbackDuravel(ref, body)
                                    SyrexLog.i("CREDITO", "AGUARDA_CREDITO enviado $ref")
                                } else {
                                    SyrexLog.w("CREDITO", "AGUARDA_CREDITO HTTP ${resp.code()} — fica na fila $ref")
                                }
                            } catch (_: Exception) {
                                SyrexLog.w("CREDITO", "AGUARDA_CREDITO fica na fila $ref")
                            }
                        }

                        filaLocal.pausar("saldo_mb_insuficiente_sim${simPreferido}")
                        return
                    }
                    MotivoSim.SEM_DISPONIVEL -> {
                        Log.w(TAG, "Sem SIM — pedido $ref")
                        activarPausaERecusar("sem_sim_disponivel", ref)
                        enviarCallbackErro(ref, numero, mb, tentativa,
                            status = "ERRO", estado = "SALDO_INSUFICIENTE", motivo = "sem_sim_disponivel")
                        return
                    }
                    MotivoSim.OK, MotivoSim.PREFERIDO_ESGOTADO -> {}
                }

                simEscolhido = escolha.sim
                if (escolha.motivo == MotivoSim.PREFERIDO_ESGOTADO) {
                    Log.i(TAG, "SIM$simPreferido não serve → SIM$simEscolhido")
                }
            }
        }

        val p = Pedido(
            ref = ref, numero = numero, mb = mb, sim = simEscolhido,
            tentativa = tentativa, status = Pedido.Status.INICIANDO,
            tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
        )
        consultarBot(pedidoJson, simEscolhido)
        pedidos.preparar(p)
        synchronized(this) {
            busy = true
            estadoAtual = "OCUPADO ref=$ref"
            refAtual = ref
        }
        actualizarNotificacao()
        executarTransferencia(
            TransferRequest(
                ref = ref, numero = numero, mb = mb, preferredSim = simEscolhido,
                tentativa = tentativa, tipoPacote = tipoPacote,
                produtoId = produtoId, precoMT = precoMT
            ),
            pedidoJsonOrigem = pedidoJson
        )
    }

    // ============================================================
    // TRANSFERÊNCIA
    // ============================================================
    private suspend fun executarTransferencia(req: TransferRequest, pedidoJsonOrigem: JsonObject? = null) {
        transferenciaEmCurso = true
        val numeroEnvio = numeroEnvioPara(req.ref)
        SyrexLog.i("USSD", "start envio=$numeroEnvio ${req.ref} ${req.mb}MB [${req.tipoPacote}]")
        // USSD rápido: não bloquear arranque do USSD à espera do TTS
        pedidos.actualizarStatus(req.ref, Pedido.Status.PROCESSANDO)
        tts.iniciarUssd()
        val deferred = CompletableDeferred<TransferResult>()
        transferEngine.runTransfer(
            req.copy(iniciarAte = iniciarAte),
            onLog = { Log.d(TAG, it) },
            onDone = { r -> if (!deferred.isCompleted) deferred.complete(r) }
        )

        // v2.2 PONTO 1 — TIMEOUT DURO 90s (com cancelamento real da coroutine USSD):
        val resultado = try {
            withTimeoutOrNull(90_000L) { deferred.await() }
                ?: run {
                    Log.w(TAG, "⏱ Timeout 90s em executarTransferencia ref=${req.ref} → INDETERMINADO")
                    SyrexLog.w("USSD", "timeout_90s ref=${req.ref}")
                    // ANTI-DUPLICAÇÃO: matar coroutine zumbi do TransferEngine antes de fechar USSD
                    transferEngine.cancelarOperacaoAtual("timeout_90s_${req.ref}")
                    try {
                        com.meganet.syrex.ussd.UssdScreen.fecharUssdSeguro { }
                    } catch (e: Exception) {
                        Log.w(TAG, "fecharUssdSeguro: ${e.message}")
                    }
                    TransferResult(
                        "INDETERMINADO",
                        "INDETERMINADO",
                        req.preferredSim,
                        "timeout_90s",
                        0, null, ""
                    )
                }
        } catch (e: CancellationException) {
            transferEngine.cancelarOperacaoAtual("cancel_executor_${req.ref}")
            tts.terminarUssd()
            synchronized(this) {
                busy = false
                transferenciaEmCurso = false
                estadoAtual = "LIVRE"
                refAtual = ""
            }
            throw e
        }
        tts.terminarUssd()
        transferenciaEmCurso = false
        SyrexLog.i("USSD", "fim ${req.ref} status=${resultado.status} ${resultado.erroMotivo}")
        // 3.7 · E — alimentar a regra de pausa automática com o desfecho real
        try {
            registarDesfecho(
                sucesso = resultado.status.equals("SUCESSO", ignoreCase = true) ||
                          resultado.status.equals("OK", ignoreCase = true),
                ref = req.ref
            )
        } catch (e: Exception) {
            Log.w(TAG, "registarDesfecho: ${e.message}")
        }

        // v2.4 — audit do resultado
        com.meganet.syrex.util.AuditLog.event(
            req.ref, "RESULTADO",
            "status" to resultado.status,
            "estado" to resultado.estado,
            "motivo" to resultado.erroMotivo,
            "conta" to resultado.contarNoContador,
            "mbReal" to resultado.mbReal
        )

        if (paidRef(req.ref)) persistirResultadoPago(req, resultado)
        var deveEnviarCallback = true

        // 3.3 · gravar a prova antes de qualquer ramo a poder descartar
        guardarEvidencia(req.ref, resultado)

        when (resultado.status) {
            "OK" -> {
                retryCounterMemoria.remove(req.ref)
                ultimoMotivoMemoria.remove(req.ref)
                if (req.tipoPacote != TipoPacote.TRANSFER_MT) {
                    stats.registarSucesso(req.mb)
                } else {
                    stats.registarSucesso(0)
                }

                if (req.tipoPacote == TipoPacote.DIARIO) {
                    if (resultado.contarNoContador && contador.podeTransferir(resultado.sim)) {
                        contador.incrementar(resultado.sim)
                    } else if (!resultado.contarNoContador) {
                        SyrexLog.i("SVC", "transferência OK mas NÃO conta no limite (bug Vodacom)")
                    }
                } else {
                    SyrexLog.i("SVC", "compra ${req.tipoPacote} OK → contador diário NÃO incrementado")

                    if (req.tipoPacote == TipoPacote.TRANSFER_MT) {
                        SyrexLog.i("CREDITO",
                            "transferência MT OK — SIM${resultado.sim} (-${req.mb} MT)")
                        Log.i(TAG, "💳 Transferência MT SIM${resultado.sim}: -${req.mb} MT")
                    } else if (req.precoMT > 0) {
                        val simUsado = resultado.sim.ifBlank { req.preferredSim }
                        val saldoAntesMt = transferEngine.balanceStore().get(simUsado).mt ?: 0f
                        val depois = transferEngine.balanceStore()
                            .descontarMt(simUsado, req.precoMT.toFloat()).mt ?: 0f
                        SyrexLog.i("CREDITO",
                            "compra ${req.tipoPacote} OK — MT SIM$simUsado: " +
                                "$saldoAntesMt → $depois (-${req.precoMT})")
                        Log.i(TAG, "💳 MT SIM$simUsado: $saldoAntesMt → $depois (-${req.precoMT})")
                    }
                }

                pedidos.actualizarStatus(req.ref, Pedido.Status.OK)
                tts.falar(VoiceEvent.ENVIO_SUCESSO, mapOf("X" to numeroEnvio.toString()))
                if (stats.verificarMarco50(contador)) {
                    Log.i(TAG, "Marco 50% atingido")
                }
                if (req.tipoPacote == TipoPacote.DIARIO && contador.ambosEsgotados()) {
                    tts.falar(VoiceEvent.LIMITE)
                    activarPausaERecusar("limite_contadores", req.ref)
                    Log.w(TAG, "Limite atingido — troca os cartões")
                }
            }

            "PARCIAL" -> {
                // ANTI-DUPLICAÇÃO: envio parcial JÁ transferiu mbReal → NUNCA repetir valor total!
                retryCounterMemoria.remove(req.ref)
                ultimoMotivoMemoria.remove(req.ref)
                val mbEnviado = resultado.mbReal.coerceAtLeast(0)
                if (mbEnviado > 0) {
                    stats.registarSucesso(mbEnviado)
                    if (req.tipoPacote == TipoPacote.DIARIO &&
                        resultado.contarNoContador &&
                        contador.podeTransferir(resultado.sim)) {
                        contador.incrementar(resultado.sim)
                    }
                }
                val motivoParcial = resultado.erroMotivo.ifBlank { "parcial_${mbEnviado}/${req.mb}" }
                // Marcado INDETERMINADO no store local para impedir qualquer reexecução automática
                pedidos.actualizarStatus(req.ref, Pedido.Status.INDETERMINADO, motivoParcial)
                SyrexLog.w("USSD", "PARCIAL ${req.ref}: $mbEnviado/${req.mb}MB — SEM retry automático")
                Log.w(TAG, "⚠ PARCIAL ${req.ref} ($mbEnviado/${req.mb}MB) — retry bloqueado")
                try {
                    com.meganet.syrex.util.FalhaNotifier.notificar(
                        applicationContext, req.ref, motivoParcial,
                        "Enviados $mbEnviado de ${req.mb} MB. Não reenviado automaticamente."
                    )
                } catch (_: Exception) {}
            }

            "INDETERMINADO" -> {
                // ANTI-DUPLICAÇÃO: resultado incerto após envio USSD → NUNCA fazer retry!
                retryCounterMemoria.remove(req.ref)
                ultimoMotivoMemoria.remove(req.ref)
                stats.registarFalha()
                val motivoInd = resultado.erroMotivo.ifBlank { "indeterminado" }
                pedidos.actualizarStatus(req.ref, Pedido.Status.INDETERMINADO, motivoInd)
                SyrexLog.w("USSD", "INDETERMINADO ${req.ref} ($motivoInd) — retry BLOQUEADO")
                Log.w(TAG, "🚨 INDETERMINADO ${req.ref} ($motivoInd) — NUNCA reenviar automaticamente")
                try {
                    com.meganet.syrex.util.FalhaNotifier.notificar(
                        applicationContext, req.ref, motivoInd,
                        "Resultado indeterminado — verifica o saldo antes de reenviar."
                    )
                } catch (_: Exception) {}
                tts.falar(VoiceEvent.ENVIO_FALHOU, mapOf("X" to numeroEnvio.toString()))
                scope.launch {
                    enviarAlertaIndeterminado(
                        ref = req.ref, numero = req.numero, mb = req.mb,
                        sim = resultado.sim, motivo = motivoInd, origem = "ussd_indeterminado",
                        tipoPacote = req.tipoPacote.name, produtoId = req.produtoId, precoMT = req.precoMT
                    )
                }
            }

            "LIMITE" -> {
                // ANTI-DUPLICAÇÃO: limite atingido na operadora → NUNCA fazer retry!
                retryCounterMemoria.remove(req.ref)
                ultimoMotivoMemoria.remove(req.ref)
                stats.registarFalha()
                val motivoLim = resultado.erroMotivo.ifBlank { "limite_operadora" }
                pedidos.actualizarStatus(req.ref, Pedido.Status.LIMITE, motivoLim)
                SyrexLog.w("LIMITE", "operadora recusou por limite ${req.ref} ($motivoLim) — SEM retry")
                tts.falar(VoiceEvent.LIMITE)
                if (req.tipoPacote == TipoPacote.DIARIO) {
                    activarPausaERecusar(motivoLim, req.ref)
                }
            }

            else -> {
                stats.registarFalha()

            val pedidoAtual = pedidos.porRef(req.ref)
            val tentativasMemoria = retryCounterMemoria[req.ref] ?: 0
            val tentativasAnteriores = maxOf(pedidoAtual?.tentativas ?: 0, tentativasMemoria)
            val ultimoMotivo = pedidoAtual?.ultimoMotivo ?: ultimoMotivoMemoria[req.ref] ?: ""
            retryCounterMemoria[req.ref] = tentativasAnteriores + 1
            ultimoMotivoMemoria[req.ref] = resultado.erroMotivo
            val novaTentativa = tentativasAnteriores + 1
            val mesmoErro = ultimoMotivo.isNotBlank() && ultimoMotivo == resultado.erroMotivo
            val maxRetries = settings.appMaxRetries
            val ehA11yOff = resultado.erroMotivo == "acessibilidade_off"
            if (ehA11yOff) {
                tts.falar(VoiceEvent.ACESSIBILIDADE_OFF)
            }
            // SKYBYTE_SIM1_NO_RETRY_V1 — só o primeiro teste; preserva retry legado.
            val tenantNoRetry = pedidos.execucao(req.ref) != null || paidRef(req.ref) || com.meganet.syrex.util.TenantSim1Policy.isControlled(req.ref)
            val desistir = tenantNoRetry || ehA11yOff || (mesmoErro && settings.pararNoMesmoErro) ||
                novaTentativa >= maxRetries || novaTentativa >= 3

            if (desistir) {
                pedidos.marcarErroComTexto(
                    req.ref, resultado.erroMotivo, resultado.respostaOperadora,
                    novaTentativa, mesmoErro)

                // v3.3 — notificação Android visível
                try {
                    com.meganet.syrex.util.FalhaNotifier.notificar(
                        applicationContext,
                        req.ref,
                        resultado.erroMotivo.ifBlank { "desconhecido" },
                        resultado.respostaOperadora.take(200)
                    )
                } catch (_: Exception) {}
                SyrexLog.w("RETRY",
                    "desistiu ${req.ref} tentativa=$novaTentativa/$maxRetries " +
                        "mesmoErro=$mesmoErro motivo=${resultado.erroMotivo} " +
                        "texto=${resultado.respostaOperadora.take(60)}")
                Log.w(TAG, "❌ ${req.ref} desistiu (tentativa $novaTentativa/$maxRetries, mesmoErro=$mesmoErro)")
                tts.falar(VoiceEvent.ENVIO_FALHOU, mapOf("X" to numeroEnvio.toString()))
                tts.falar(VoiceEvent.FALHA,
                    mapOf("MOTIVO" to resultado.erroMotivo.ifBlank { "desconhecido" }))
                retryCounterMemoria.remove(req.ref)
                ultimoMotivoMemoria.remove(req.ref)
            } else {
                val jsonRetry = pedidoJsonOrigem?.deepCopy() ?: JsonObject().apply {
                    addProperty("acao", "transferir")
                    addProperty("ref", req.ref)
                    addProperty("numero", req.numero)
                    addProperty("mb", req.mb)
                    addProperty("sim", req.preferredSim)
                    addProperty("tentativa", req.tentativa)
                    addProperty("tipoPacote", req.tipoPacote.name)
                    addProperty("produtoId", req.produtoId)
                    addProperty("precoMT", req.precoMT)
                }
                // v3.3 FIX CRÍTICO — somar +1 para o processarPedidoJson
                // aceitar o retry (comparação é > existente.tentativas).
                // Antes: tentativa=novaTentativa → igual → rejeitado silenciosamente
                jsonRetry.addProperty("tentativa", RetryPolicy.calcularTentativaJson(novaTentativa))
                jsonRetry.addProperty("tentativas", novaTentativa)
                jsonRetry.addProperty("ultimoMotivo", resultado.erroMotivo)
                jsonRetry.addProperty("erroTexto", resultado.respostaOperadora.take(500))
                // v2.2 PONTO 9 — evidência no retry
                jsonRetry.addProperty("passoOndeFalhou", resultado.passoOndeFalhou)
                jsonRetry.addProperty("ultimoTextoEcra", resultado.ultimoTextoEcra.take(500))

                pedidos.marcarRetry(
                    ref = req.ref, motivo = resultado.erroMotivo,
                    erroTexto = resultado.respostaOperadora,
                    tentativas = novaTentativa, erroIgual = mesmoErro)

                val isErroRede = resultado.erroMotivo in setOf(
                    "ussd_inicio_falhou", "sem_resposta", "timeout_ecra_passo1", "rede_offline")
                if (isErroRede) {
                    SyrexLog.w("RETRY", "cooldown 30s por erro de rede ${resultado.erroMotivo}")
                    delay(30_000L)
                }
                val adicionou = filaLocal.adicionar(jsonRetry.toString())
                SyrexLog.w("RETRY",
                    "re-enfileirado ${req.ref} tentativa=$novaTentativa/$maxRetries " +
                        "mesmoErro=$mesmoErro motivo=${resultado.erroMotivo} adicionou=$adicionou")
                Log.w(TAG, "🔄 ${req.ref} retry $novaTentativa/$maxRetries (motivo=${resultado.erroMotivo})")
                deveEnviarCallback = false
            }
            }
        }

        Log.i(TAG, "A aguardar $DELAY_POS_USSD_MS ms + rede…")
        SyrexLog.i("CB", "aguarda pós-USSD ${DELAY_POS_USSD_MS}ms")
        delay(DELAY_POS_USSD_MS)

        val online = if (paidRef(req.ref)) NetworkGate.refresh() else withContext(Dispatchers.IO) {
            NetworkGate.awaitOnline(REDE_TIMEOUT_MS, 2_000L)
        }
        SyrexLog.i("NET", if (online) "ONLINE para callback" else "timeout rede — enfileira")

        // v2.3 — FIX BUG 1: LIBERTAR busy ANTES do callback.
        //
        // Antes: busy só era libertado se temCallbacksPendentes() == false.
        //         Se o bot estivesse offline, o callback ficava na fila e
        //         busy ficava TRUE para sempre → fila local nunca retomava.
        //
        // Agora: busy reflecte APENAS a operação USSD actual (já terminou).
        //        Callbacks correm em background (background queue processor
        //        trata-os independentemente).
        synchronized(this) {
            busy = false
            transferenciaEmCurso = false
            estadoAtual = "LIVRE"
            refAtual = ""
        }
        Log.i(TAG, "App LIVRE (USSD terminou) — callback vai em background")
        SyrexLog.i("SVC", "LIVRE (USSD terminou)")
        webSocket?.sendReady()
        actualizarNotificacao()

        if (deveEnviarCallback) {
            // v2.3 — callback em background: NÃO bloqueia o pipeline.
            // CallbackQueue guarda imediatamente; retry é feito pelo
            // processador de callbacks a cada 10s.
            enviarCallbackAsync(req, resultado)
        } else {
            Log.i(TAG, "⏭  Callback NÃO enviado (retry em curso): ref=${req.ref}")
            SyrexLog.i("CB", "retry em curso, callback adiado ref=${req.ref}")
        }
    }

    // Refresh proativo *100# pré-envio removido (modo cache-first)

    // ============================================================
    // v3.0 — REPARTIÇÃO (SPLIT)
    // ============================================================

    private data class SplitResult(
        val sim: String,
        val mbPedido: Int,
        val mbOk: Int,
        val status: String,
        val motivo: String
    )

    private suspend fun executarSplit(
        refOriginal: String,
        numero: String,
        mbTotal: Int,
        tentativa: Int,
        tipoPacote: TipoPacote,
        produtoId: String,
        precoMT: Int,
        parts: List<SplitPlanner.Part>,
        pedidoJsonOrigem: JsonObject?
    ) {
        val original = requireNotNull(pedidoJsonOrigem)
        val primeira = parts.first()
        consultarBot(original, primeira.sim, 1, minOf(primeira.mb, mbTotal), parts.size)
        // ANTI-DUPLICAÇÃO: registar refOriginal ANTES de começar para bloquear reenvios do bot
        pedidos.preparar(Pedido(
            ref = refOriginal, numero = numero, mb = mbTotal, sim = "multi",
            tentativa = tentativa, status = Pedido.Status.PROCESSANDO,
            tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
        ))
        transferenciaEmCurso = true
        synchronized(this) {
            busy = true
            estadoAtual = "REPARTIÇÃO ref=" + refOriginal
            refAtual = refOriginal
        }
        actualizarNotificacao()

        val resultados = mutableListOf<SplitResult>()
        var mbRestante = mbTotal  // v3.1 — recalculado a cada parte

        try {
            for ((idx, part) in parts.withIndex()) {
                if (!isRunning) break
                if (mbRestante <= 0) {
                    SyrexLog.i("SPLIT", "restante=0 — parando split")
                    break
                }

                if (idx > 0) delay(350L)

                // v3.1 — usar min(part.mb, mbRestante) para nunca pedir mais do que falta
                val mbParaEstaPart = minOf(part.mb, mbRestante)

                if (idx > 0) {
                    if (resultados.any { it.status == "INDETERMINADO" }) break
                    try {
                        consultarBot(original, part.sim, idx + 1, mbParaEstaPart, parts.size)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        resultados.add(SplitResult(part.sim, mbParaEstaPart, 0, "INDETERMINADO", "sem_autorizacao_parte"))
                        break
                    }
                }
                val subRef = refOriginal + "_p" + (idx + 1) + "_sim" + part.sim
                SyrexLog.i("SPLIT", "parte " + (idx + 1) + "/" + parts.size +
                    " SIM" + part.sim + " " + mbParaEstaPart + "MB" +
                    " (restante=" + mbRestante + ")")

                val subReq = TransferRequest(
                    ref = subRef,
                    numero = numero,
                    mb = mbParaEstaPart,
                    preferredSim = part.sim,
                    tentativa = 1,
                    tipoPacote = TipoPacote.DIARIO,
                    produtoId = "",
                    precoMT = 0
                )

                pedidos.preparar(Pedido(
                    ref = subRef, numero = numero, mb = mbParaEstaPart, sim = part.sim,
                    tentativa = 1, status = Pedido.Status.PROCESSANDO,
                    tipoPacote = tipoPacote, produtoId = produtoId, precoMT = precoMT
                ))

                val deferred = CompletableDeferred<TransferResult>()
                transferEngine.runTransfer(
                    subReq.copy(iniciarAte = iniciarAte),
                    onLog = { l -> SyrexLog.i("SPLIT", l) },
                    onDone = { r -> if (!deferred.isCompleted) deferred.complete(r) }
                )

                val r = try {
                    withTimeoutOrNull(90_000L) { deferred.await() }
                        ?: run {
                            transferEngine.cancelarOperacaoAtual("timeout_split_$subRef")
                            try { com.meganet.syrex.ussd.UssdScreen.fecharUssdSeguro { } } catch (_: Exception) {}
                            TransferResult("INDETERMINADO", "INDETERMINADO",
                                part.sim, "timeout_split")
                        }
                } catch (e: CancellationException) {
                    transferEngine.cancelarOperacaoAtual("cancel_split_$subRef")
                    throw e
                } catch (e: Exception) {
                    TransferResult("ERRO", "FALHA", part.sim,
                        e.message ?: "excepcao_split")
                }

                // ANTI-DUPLICAÇÃO: respeitar r.mbReal real sem forçar para mbParaEstaPart
                val mbRealFeito = when {
                    r.status == "OK" -> if (r.mbReal > 0) r.mbReal.coerceAtMost(mbParaEstaPart) else mbParaEstaPart
                    r.status == "PARCIAL" && r.mbReal > 0 -> r.mbReal.coerceAtMost(mbParaEstaPart)
                    else -> 0
                }

                SyrexLog.i("SPLIT", "  → resultado: status=" + r.status +
                    " mbReal=" + r.mbReal + " mbFeito=" + mbRealFeito)

                if (mbRealFeito > 0) {
                    // Sucesso total OU parcial (TransferEngine já atualizou o saldo do SIM)
                    stats.registarSucesso(mbRealFeito)
                    if (r.contarNoContador && contador.podeTransferir(r.sim)) {
                        contador.incrementar(r.sim)
                    }
                    pedidos.actualizarStatus(subRef, Pedido.Status.OK)
                    resultados.add(SplitResult(part.sim, mbParaEstaPart, mbRealFeito,
                        if (mbRealFeito == mbParaEstaPart) "OK" else "PARCIAL", ""))
                    mbRestante -= mbRealFeito
                } else if (r.status == "INDETERMINADO") {
                    stats.registarFalha()
                    pedidos.actualizarStatus(subRef, Pedido.Status.INDETERMINADO, r.erroMotivo)
                    resultados.add(SplitResult(part.sim, mbParaEstaPart, 0, "INDETERMINADO", r.erroMotivo))
                    SyrexLog.w("SPLIT", "parte $subRef INDETERMINADO — interrompendo split para evitar duplicação")
                    break
                } else {
                    stats.registarFalha()
                    pedidos.actualizarStatus(subRef, Pedido.Status.ERRO, r.erroMotivo)
                    resultados.add(SplitResult(part.sim, mbParaEstaPart, 0, r.status, r.erroMotivo))
                }
            }
        } finally {
            transferenciaEmCurso = false
            synchronized(this) {
                busy = false
                estadoAtual = "LIVRE"
                refAtual = ""
            }
            webSocket?.sendReady()
            actualizarNotificacao()
        }

        // ─── Compõe resultado agregado (sem desconto duplo: TransferEngine já atualizou saldo) ───
        val totalOk = resultados.sumOf { it.mbOk }
        val temIndeterminado = resultados.any { it.status == "INDETERMINADO" }
        val statusFinal = when {
            totalOk >= mbTotal -> "OK"
            temIndeterminado -> "INDETERMINADO"
            totalOk > 0 -> "PARCIAL"
            else -> "ERRO"
        }
        val estadoFinal = when (statusFinal) {
            "OK" -> "SUCESSO"
            "PARCIAL" -> "PARCIAL"
            "INDETERMINADO" -> "INDETERMINADO"
            else -> "FALHA"
        }

        // ANTI-DUPLICAÇÃO: PARCIAL e INDETERMINADO ficam terminais (INDETERMINADO) para nunca re-executar o split
        val pedidoStatus = when (statusFinal) {
            "OK" -> Pedido.Status.OK
            "PARCIAL", "INDETERMINADO" -> Pedido.Status.INDETERMINADO
            else -> Pedido.Status.ERRO
        }
        val motivoAgregado = when (statusFinal) {
            "PARCIAL" -> "parcial_${totalOk}/${mbTotal}"
            "INDETERMINADO" -> "indeterminado_split_${totalOk}/${mbTotal}"
            else -> ""
        }
        pedidos.actualizarStatus(refOriginal, pedidoStatus, motivoAgregado)

        Log.i(TAG, "🔀 Split concluído " + refOriginal + " " + statusFinal +
            " " + totalOk + "/" + mbTotal + "MB")
        SyrexLog.i("SPLIT", "fim ref=" + refOriginal + " " + statusFinal +
            " " + totalOk + "/" + mbTotal + "MB")

        // Callback único
        enviarCallbackSplit(refOriginal, numero, mbTotal, tentativa,
            tipoPacote, produtoId, precoMT, resultados, totalOk, statusFinal, estadoFinal)
    }

    private suspend fun enviarCallbackSplit(
        ref: String,
        numero: String,
        mbTotal: Int,
        tentativa: Int,
        tipoPacote: TipoPacote,
        produtoId: String,
        precoMT: Int,
        resultados: List<SplitResult>,
        totalOk: Int,
        statusFinal: String,
        estadoFinal: String
    ) {
        val url = settings.botUrl
        if (url.isEmpty()) return

        val splitArr = com.google.gson.JsonArray()
        resultados.forEach { r ->
            val o = JsonObject().apply {
                addProperty("sim", r.sim)
                addProperty("mb_pedido", r.mbPedido)
                addProperty("mb_ok", r.mbOk)
                addProperty("status", if (pedidos.porRef(ref)?.status == Pedido.Status.OK) "OK" else r.status)
                addProperty("motivo", r.motivo)
            }
            splitArr.add(o)
        }

        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("ref", ref)
            addProperty("status", statusFinal)
            addProperty("estado", estadoFinal)
            addProperty("sim", "multi")
            addProperty("numero", numero)
            addProperty("mb", mbTotal)
            addProperty("mb_transferidos", totalOk)
            addProperty("mb_falhados", mbTotal - totalOk)
            addProperty("parcial", statusFinal == "PARCIAL")
            add("split", splitArr)
            addProperty("tentativa", tentativa)
            addProperty("erro_motivo", if (statusFinal != "OK") "parcial_ou_falha" else "")
            addProperty("device_id", settings.deviceId)
            pedidos.atribuicao(ref)?.let { addProperty("assignment_id", it) }
            pedidos.execucao(ref)?.let { addProperty("execution_id", it) }
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
            addProperty("limite_sim1", contador.limiteSim1())
            addProperty("limite_sim2", contador.limiteSim2())
            try {
                val bStore = transferEngine.balanceStore()
                val b1 = bStore.get("1")
                val b2 = bStore.get("2")
                addProperty("saldo_sim1", b1.mb ?: -1)
                addProperty("saldo_sim2", b2.mb ?: -1)
                addProperty("saldo_mt_sim1", b1.mt ?: -1)
                addProperty("saldo_mt_sim2", b2.mt ?: -1)
            } catch (_: Exception) {}
            addProperty("timestamp", System.currentTimeMillis() / 1000)
            addProperty("tipoPacote", tipoPacote.name)
            addProperty("produtoId", produtoId)
            addProperty("precoMT", precoMT)
        }

        enfileirarCallbackDuravel(ref, body)
        com.meganet.syrex.util.Heartbeat.enviarAgora(
            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
        )
        try {
            val resp = withContext(Dispatchers.IO) {
                ApiClient.get(url).transferiste(body)
            }
            if (resp.isSuccessful) {
                removerCallbackDuravel(ref, body)
                SyrexLog.i("CB", "split enviado " + ref + " " + statusFinal)
            } else {
                SyrexLog.w("CB", "split HTTP ${resp.code()} — fica na fila " + ref)
            }
        } catch (_: Exception) {
            SyrexLog.w("CB", "split fica na fila " + ref)
        }
    }

    /**
     * Callback imediato para AGUARDA_LIMITE.
     * Usado quando ambos SIMs estão no limite e o pedido vai para fila.
     */
    private suspend fun enviarCallbackLimite(
        ref: String, numero: String, mb: Int, tentativa: Int, motivo: String
    ) {
        val url = settings.botUrl
        if (url.isEmpty()) return

        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("ref", ref)
            addProperty("status", "AGUARDA_LIMITE")
            addProperty("estado", "LIMITE")
            addProperty("motivo", motivo)
            addProperty("sim", "0")
            addProperty("numero", numero)
            addProperty("mb", mb)
            addProperty("tentativa", tentativa)
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
            addProperty("limite_sim1", contador.limiteSim1())
            addProperty("limite_sim2", contador.limiteSim2())
            addProperty("device_id", settings.deviceId)
            pedidos.atribuicao(ref)?.let { addProperty("assignment_id", it) }
            pedidos.execucao(ref)?.let { addProperty("execution_id", it) }
            try {
                val bStore = transferEngine.balanceStore()
                val b1 = bStore.get("1")
                val b2 = bStore.get("2")
                addProperty("saldo_sim1", b1.mb ?: -1)
                addProperty("saldo_sim2", b2.mb ?: -1)
                addProperty("saldo_mt_sim1", b1.mt ?: -1)
                addProperty("saldo_mt_sim2", b2.mt ?: -1)
            } catch (_: Exception) {}
            addProperty("timestamp", System.currentTimeMillis() / 1000)
        }

        enfileirarCallbackDuravel(ref, body)
        com.meganet.syrex.util.Heartbeat.enviarAgora(
            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
        )
        if (!NetworkGate.refresh()) {
            SyrexLog.w("LIMITE", "callback limite offline — fila ref=" + ref)
            return
        }
        try {
            val resp = withContext(Dispatchers.IO) {
                ApiClient.get(url).transferiste(body)
            }
            if (resp.isSuccessful) {
                removerCallbackDuravel(ref, body)
                SyrexLog.i("LIMITE", "callback AGUARDA_LIMITE enviado ref=" + ref)
            } else {
                SyrexLog.w("LIMITE", "callback limite HTTP ${resp.code()} — fica na fila ref=" + ref)
            }
        } catch (_: Exception) {
            SyrexLog.w("LIMITE", "callback limite fica na fila ref=" + ref)
        }
    }

    // ============================================================
    // CALLBACK
    // ============================================================
    private suspend fun enviarAlertaIndeterminado(
        ref: String, numero: String, mb: Int, sim: String,
        motivo: String, origem: String,
        tipoPacote: String = "DIARIO", produtoId: String = "", precoMT: Int = 0
    ) {
        val url = settings.botUrl
        if (url.isEmpty()) {
            SyrexLog.w("ALERTA", "sem URL do bot — alerta não enviado ref=$ref")
            return
        }
        val body = com.google.gson.JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("acao", "alerta_indeterminado")
            addProperty("ref", ref)
            addProperty("numero", numero)
            addProperty("mb", mb)
            addProperty("sim", sim)
            addProperty("motivo", motivo.take(300))
            addProperty("origem", origem)
            addProperty("device_id", settings.deviceId)
            addProperty("timestamp", System.currentTimeMillis())
            addProperty("tipoPacote", tipoPacote)
            addProperty("produtoId", produtoId)
            addProperty("precoMT", precoMT)
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
        }
        try {
            enfileirarCallbackDuravel("ALERTA_$ref", body)
            SyrexLog.w("ALERTA", "INDETERMINADO ref=$ref origem=$origem → enfileirado")
            Log.w(TAG, "🚨 Alerta INDETERMINADO enfileirado: $ref ($origem)")

            if (NetworkGate.refresh()) {
                val resp = withContext(Dispatchers.IO) {
                    ApiClient.get(url).transferiste(body)
                }
                if (resp.isSuccessful) {
                    removerCallbackDuravel("ALERTA_$ref", body)
                    SyrexLog.i("ALERTA", "enviado OK ref=$ref")
                    Log.i(TAG, "✓ Alerta INDETERMINADO enviado: $ref")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyrexLog.e("ALERTA", "falha ao enviar ref=$ref: ${e.message}")
            Log.e(TAG, "Falha alerta INDETERMINADO: ${e.message}")
        }
    }

    /**
     * v2.3 — Envia callback em background.
     *
     * A CallbackQueue já tem o payload (é adicionada dentro do método
     * enviarCallbackComFila). Se a primeira tentativa falhar, o
     * processador de callbacks (iniciarProcessadorFila) retoma em ≤10s.
     *
     * NÃO bloqueia: retorna imediatamente. O pipeline USSD do próximo
     * pedido já pode arrancar.
     */
    private fun enviarCallbackAsync(req: TransferRequest, r: TransferResult) {
        scope.launch(Dispatchers.IO) {
            try {
                enviarCallbackComFila(req, r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "enviarCallbackAsync falhou ref=${req.ref}: ${e.message}")
                SyrexLog.e("CB", "callback async falhou ${req.ref}: ${e.message}")
            }
        }
    }

    private suspend fun enviarCallbackComFila(req: TransferRequest, r: TransferResult) {
        val url = settings.botUrl
        if (url.isEmpty()) return
        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("ref", req.ref)
            val finalStatus = if (pedidos.porRef(req.ref)?.status == Pedido.Status.OK) "OK" else r.status
            val finalEstado = if (finalStatus == "OK") "SUCESSO" else r.estado
            addProperty("status", finalStatus)
            addProperty("estado", finalEstado)
            addProperty("sim", r.sim)
            addProperty("numero", req.numero)
            addProperty("mb", req.mb)
            if (r.status == "PARCIAL" && r.mbReal > 0) {
                addProperty("mb_transferidos", r.mbReal)
                addProperty("mb_falhados", (req.mb - r.mbReal).coerceAtLeast(0))
                addProperty("parcial", true)
            }
            if (req.tipoPacote == TipoPacote.TRANSFER_MT) {
                addProperty("unidade", "MT")
            } else {
                addProperty("unidade", "MB")
            }
            addProperty("tentativa", req.tentativa)
            addProperty("erro_motivo", r.erroMotivo)
            if (r.respostaOperadora.isNotBlank()) {
                addProperty("erro_texto", r.respostaOperadora.take(500))
            }
            addProperty("device_id", settings.deviceId)
            pedidos.atribuicao(req.ref)?.let { addProperty("assignment_id", it) }
            pedidos.execucao(req.ref)?.let { addProperty("execution_id", it) }
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
            addProperty("limite_sim1", contador.limiteSim1())
            addProperty("limite_sim2", contador.limiteSim2())
            try {
                val bStore = transferEngine.balanceStore()
                val b1 = bStore.get("1")
                val b2 = bStore.get("2")
                addProperty("saldo_sim1", b1.mb ?: -1)
                addProperty("saldo_sim2", b2.mb ?: -1)
                addProperty("saldo_mt_sim1", b1.mt ?: -1)
                addProperty("saldo_mt_sim2", b2.mt ?: -1)
            } catch (_: Exception) {}
            if (r.passoOndeFalhou > 0) {
                addProperty("passo_onde_falhou", r.passoOndeFalhou)
            }
            if (r.erroMotivo.isNotBlank()) {
                val humano = com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(r.erroMotivo)
                if (humano.isNotBlank()) addProperty("motivo_humano", humano)
            }
            addProperty("versao_app", com.meganet.syrex.util.AppInfo.versaoApp(applicationContext))
            addProperty("timestamp", System.currentTimeMillis() / 1000)
            addProperty("tipoPacote", req.tipoPacote.name)
            addProperty("produtoId", req.produtoId)
            addProperty("precoMT", req.precoMT)
            addProperty("verificacao_recomendada", r.verificacaoRecomendada)
            // SKYBYTE_EXECUTOR_EVIDENCE_V1 — apenas relata; não decide sucesso.
            addProperty("executor_callback_version", 1)
            addProperty("resposta_operadora", r.respostaOperadora.take(1000))
            if (r.mbReal > 0) addProperty("mb_real", r.mbReal)
            // SKYBYTE_EXECUTOR_EVIDENCE_V1_END
            if (r.verificacaoRecomendada) {
                addProperty("confirmacao", "ambigua_operadora")
                addProperty("aviso_cliente", "Operadora respondeu 'nao permitida'. " +
                    "Sistema assumiu sucesso. Confirma que os megas entraram na conta.")
            }
        }
        enfileirarCallbackDuravel(req.ref, body)
        // Heartbeat extra com saldos frescos (o bot usa para filtrar pedidos).
        com.meganet.syrex.util.Heartbeat.enviarAgora(
            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
        )
        SyrexLog.i("CB", "enfileirado ${req.ref}")

        for ((i, delayMs) in RETRY_INTERVALOS.withIndex()) {
            if (delayMs > 0) {
                Log.w(TAG, "Callback retry $i — aguarda ${delayMs / 1000}s")
                delay(delayMs)
            }
            if (!NetworkGate.refresh()) {
                SyrexLog.w("CB", "retry $i offline")
                continue
            }
            try {
                val resp = withContext(Dispatchers.IO) {
                    ApiClient.get(url).transferiste(body)
                }
                if (resp.isSuccessful) {
                    removerCallbackDuravel(req.ref, body)
                    SyrexLog.i("CB", "OK ${req.ref} tentativa ${i + 1}")
                    Log.i(TAG, "✓ Callback enviado ${req.ref} (tentativa ${i + 1})")
                    com.meganet.syrex.util.AuditLog.event(req.ref, "CALLBACK_OK", "tentativa" to (i + 1))
                    return
                }
                SyrexLog.w("CB", "HTTP ${resp.code()} tentativa ${i + 1}")
                Log.w(TAG, "Callback HTTP ${resp.code()} (tentativa ${i + 1})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SyrexLog.w("CB", "ERRO tentativa ${i + 1}: ${e.message}")
                Log.w(TAG, "Callback ERRO (tentativa ${i + 1}): ${e.message}")
                com.meganet.syrex.util.AuditLog.event(req.ref, "CALLBACK_RETRY", "tentativa" to (i + 1), "erro" to (e.message?.take(100) ?: ""))
            }
        }
        Log.w(TAG, "Callback ${req.ref} ficou na fila para retry automático")
        SyrexLog.w("CB", "fica na fila ${req.ref}")
    }

    private suspend fun enviarCallbackErro(
        ref: String, numero: String, mb: Int, tentativa: Int,
        status: String = "ERRO", estado: String, motivo: String
    ) {
        val url = settings.botUrl
        if (url.isEmpty()) return
        val balanceStore = transferEngine.balanceStore()
        val s1 = balanceStore.get("1").mb
        val s2 = balanceStore.get("2").mb
        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("ref", ref)
            addProperty("status", status)
            addProperty("estado", estado)
            addProperty("sim", "0")
            addProperty("numero", numero)
            addProperty("mb", mb)
            addProperty("tentativa", tentativa)
            addProperty("erro_motivo", motivo)
            addProperty("erro_texto", motivo)
            addProperty("device_id", settings.deviceId)
            pedidos.atribuicao(ref)?.let { addProperty("assignment_id", it) }
            pedidos.execucao(ref)?.let { addProperty("execution_id", it) }
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
            addProperty("limite_sim1", contador.limiteSim1())
            addProperty("limite_sim2", contador.limiteSim2())
            addProperty("saldo_sim1", s1 ?: -1)
            addProperty("saldo_sim2", s2 ?: -1)
            try {
                val bStore = transferEngine.balanceStore()
                addProperty("saldo_mt_sim1", bStore.get("1").mt ?: -1)
                addProperty("saldo_mt_sim2", bStore.get("2").mt ?: -1)
            } catch (_: Exception) {}
            // motivo_humano_cb_err — sintonia bot v3.5
            val humanoErr = com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(motivo)
            if (humanoErr.isNotBlank()) addProperty("motivo_humano", humanoErr)
            addProperty("versao_app", com.meganet.syrex.util.AppInfo.versaoApp(applicationContext))
            addProperty("timestamp", System.currentTimeMillis() / 1000)
        }
        enfileirarCallbackDuravel(ref, body)
        com.meganet.syrex.util.Heartbeat.enviarAgora(
            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
        )
        if (!NetworkGate.refresh()) {
            SyrexLog.w("CB", "erro $motivo offline — fila")
            return
        }
        try {
            val resp = withContext(Dispatchers.IO) {
                ApiClient.get(url).transferiste(body)
            }
            if (resp.isSuccessful) {
                removerCallbackDuravel(ref, body)
                SyrexLog.i("CB", "$status $motivo $ref")
                Log.i(TAG, "📡 Callback $estado enviado | $ref | $motivo")
            } else {
                Log.w(TAG, "📡 Callback $estado HTTP ${resp.code()} — fica na fila")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Callback $estado erro: ${e.message} — fica na fila")
        }
    }

    // ============================================================
    // CONSULTA
    // ============================================================
    private suspend fun tratarConsulta(pedidoJson: JsonObject) {
        val ref = pedidoJson.get("ref")?.asString ?: return
        Log.i(TAG, "📊 Consulta: ref=$ref")
        SyrexLog.i("CONSULTA", ref)
        // 3.5 · até aqui a consulta era muda; quem ouvia era o "Pedido de 0 MB" da fila.
        tts.falar(VoiceEvent.CONSULTA_RECEBIDA)
        val url = settings.botUrl
        if (url.isEmpty()) return

        val simParam = pedidoJson.get("sim")?.takeIf { !it.isJsonNull }?.asString ?: "0"
        if ((simParam == "1" || simParam == "2") && (busy || transferenciaEmCurso)) {
            SyrexLog.w("CONSULTA", "consulta *100# ignorada (transferência em curso) — usando cache")
        } else if (simParam == "1" || simParam == "2") {
            Log.i(TAG, "consulta forca *100# SIM$simParam")
            val done = CompletableDeferred<Unit>()
            transferEngine.runConsultaSaldo(
                sim = simParam,
                onLog = { Log.d(TAG, "[refresh$simParam] $it") },
                onDone = { ok, _ ->
                    SyrexLog.i("CONSULTA", "refresh sim=$simParam ok=$ok")
                    done.complete(Unit)
                }
            )
            try { withTimeoutOrNull(15_000L) { done.await() } } catch (e: Exception) {
            Log.w(TAG, "consulta await: ${e.message}")
        }
        }
        val balanceStore = transferEngine.balanceStore()
        val saldo1 = balanceStore.get("1").mb
        val saldo2 = balanceStore.get("2").mb
        val mt1 = balanceStore.get("1").mt
        val mt2 = balanceStore.get("2").mt
        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("ref", ref)
            addProperty("status", "OK")
            addProperty("estado", "CONSULTA")
            addProperty("device_id", settings.deviceId)
            addProperty("sim", if (simParam == "1" || simParam == "2") simParam else "0")
            addProperty("numero", "")
            addProperty("mb", 0)
            addProperty("tentativa", 1)
            addProperty("erro_motivo", "")
            addProperty("count_sim1", contador.countSim1())
            addProperty("count_sim2", contador.countSim2())
            addProperty("limite_sim1", contador.limiteSim1())
            addProperty("limite_sim2", contador.limiteSim2())
            addProperty("saldo_sim1", saldo1 ?: -1)
            addProperty("saldo_sim2", saldo2 ?: -1)
            addProperty("saldo_mt_sim1", mt1 ?: -1)
            addProperty("saldo_mt_sim2", mt2 ?: -1)
            addProperty("timestamp", System.currentTimeMillis() / 1000)
        }
        if (!NetworkGate.refresh()) {
            enfileirarCallbackDuravel(ref, body)
            com.meganet.syrex.util.Heartbeat.enviarAgora(
                applicationContext, settings, contador, pedidos, filaLocal, "saldo"
            )
            SyrexLog.w("CONSULTA", "offline — fila")
            return
        }
        try {
            val resp = withContext(Dispatchers.IO) { ApiClient.get(url).transferiste(body) }
            if (resp.isSuccessful) {
                Log.i(TAG, "📊 Consulta enviada | mb: $saldo1/$saldo2 | mt: $mt1/$mt2")
            } else {
                enfileirarCallbackDuravel(ref, body)
                Log.w(TAG, "📊 Consulta HTTP ${resp.code()} — ficou na fila")
            }
        } catch (e: Exception) {
            enfileirarCallbackDuravel(ref, body)
            Log.e(TAG, "Consulta ERRO: ${e.message}")
        }
        com.meganet.syrex.util.Heartbeat.enviarAgora(
            applicationContext, settings, contador, pedidos, filaLocal, "saldo"
        )

        // 3.5 · dizer o saldo que ficou registado (o mesmo que foi para o bot)
        // 3.7 · mas com a idade do dado: cache não é "agora", e sem leitura
        //       nenhuma não se inventam gigabytes.
        try {
            fun gb(v: Int?): String =
                if (v == null || v < 0) "sem leitura"
                else Formatters.dec(v / 1024f, 2)
            fun idade(ms: Long): String {
                if (ms <= 0L) return "origem desconhecida"
                val min = ms / 60_000L
                return when {
                    min < 1L  -> "menos de um minuto"
                    min < 60L -> "há $min minutos"
                    min < 1440L -> "há ${min / 60L} horas"
                    else -> "há ${min / 1440L} dias"
                }
            }
            val agora = System.currentTimeMillis()
            val lidos = listOfNotNull(
                balanceStore.get("1").updatedAt.takeIf { it > 0L },
                balanceStore.get("2").updatedAt.takeIf { it > 0L }
            )
            val maisRecente = lidos.maxOrNull() ?: 0L
            // 3.8 · A6 — leitura fresca: pode ter destravado pedidos em espera
            try {
                com.meganet.syrex.service.ExecutorService.pedirVerificacaoCreditoSeACorrer("consulta_saldo")
            } catch (e: Exception) {
                Log.w(TAG, "gatilho crédito: \${e.message}")
            }
            val semNada = (saldo1 == null || saldo1 < 0) && (saldo2 == null || saldo2 < 0)
            val recente = maisRecente > 0L && (agora - maisRecente) < 10 * 60_000L
            when {
                semNada -> tts.falar(VoiceEvent.SALDO_SEM_LEITURA)
                recente -> tts.falar(
                    VoiceEvent.SALDO_ACTUALIZADO,
                    mapOf("S1" to gb(saldo1), "S2" to gb(saldo2))
                )
                else -> tts.falar(
                    VoiceEvent.SALDO_ACTUALIZADO_IDADE,
                    mapOf(
                        "S1" to gb(saldo1),
                        "S2" to gb(saldo2),
                        "IDADE" to idade(agora - maisRecente)
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "voz do saldo: ${e.message}")
        }

    }

    // ============================================================
    // AGENDAMENTO
    // ============================================================
    private fun deveEstarPausado(): Boolean {
        if (!settings.agendamentoAtivo) return false
        if (busy) return false
        val agora = Calendar.getInstance()
        val horaAgora = agora.get(Calendar.HOUR_OF_DAY) * 60 + agora.get(Calendar.MINUTE)
        val ligar = parseHora(settings.horaLigar) ?: (6 * 60 + 30)
        val desligar = parseHora(settings.horaDesligar) ?: (22 * 60)
        return if (ligar <= desligar) {
            horaAgora < ligar || horaAgora >= desligar
        } else {
            horaAgora < ligar && horaAgora >= desligar
        }
    }

    private fun parseHora(hhmm: String): Int? {
        val partes = hhmm.split(":")
        if (partes.size != 2) return null
        val h = partes[0].toIntOrNull() ?: return null
        val m = partes[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    // ============================================================
    // CONTROLO REMOTO
    // ============================================================
    private suspend fun processarControle(obj: JsonObject) {
        val action = obj.get("action")?.asString?.lowercase() ?: return
        val pin = obj.get("pin")?.asString ?: ""
        val sim = obj.get("sim")?.asString ?: ""
        val mode = obj.get("mode")?.asString?.lowercase() ?: ""

        Log.i(TAG, "control action=$action sim=$sim mode=$mode")
        SyrexLog.i("CTRL", "action=$action sim=$sim mode=$mode")

        when (action) {
            "pausar" -> {
                settings.activarPausaOperacional("manual_remoto")
                settings.servicoPausado = true
                filaLocal.pausar("manual_remoto")
                actualizarNotificacao()
                SyrexLog.i("CTRL", "pausa operacional ACTIVA")
            }
            "retomar" -> {
                settings.limparPausaOperacional()
                settings.servicoPausado = false
                filaLocal.retomar()
                actualizarNotificacao()
                SyrexLog.i("CTRL", "pausa operacional REMOVIDA")
                SyrexLog.i("CTRL", "fila local tem ${filaLocal.tamanho()} pedido(s)")
                Log.i(TAG, "retomar: fila local tem ${filaLocal.tamanho()} pedido(s)")
                if (filaLocal.tamanho() > 0 && !busy) {
                    Log.i(TAG, "retomar: a forçar processamento da fila")
                }
            }
            "consulta" -> {
                if (busy || transferenciaEmCurso) {
                    SyrexLog.w("CTRL", "ctrl consulta ignorada (transferência em curso)")
                } else if (sim == "1" || sim == "2") {
                    transferEngine.runConsultaSaldo(
                        sim = sim,
                        onLog = { Log.d(TAG, "[ctrl$sim] $it") },
                        onDone = { ok, _ -> SyrexLog.i("CTRL", "consulta sim=$sim ok=$ok") }
                    )
                }
            }
            "lock" -> {
                if (!settings.temPinLock()) {
                    Log.w(TAG, "Comando 'lock' ignorado — nenhum PIN configurado (evita bloqueio permanente)")
                    SyrexLog.w("CTRL", "lock recusado: sem PIN configurado")
                } else {
                    try {
                        val intent = android.content.Intent()
                        intent.setClassName(applicationContext, "com.meganet.syrex.ui.ScreenLockActivity")
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(intent)
                        SyrexLog.i("CTRL", "screen lock activado")
                    } catch (e: Exception) {
                        Log.w(TAG, "lock: ${e.message}")
                    }
                }
            }
            "unlock" -> {
                try {
                    val intent = android.content.Intent("com.meganet.syrex.action.UNLOCK_FROM_BOT")
                    intent.setPackage(packageName)
                    sendBroadcast(intent)
                    SyrexLog.i("CTRL", "screen lock removido")
                } catch (e: Exception) {
                    Log.w(TAG, "unlock: ${e.message}")
                }
            }
            "setpin" -> {
                try {
                    settings.definirPinLock(pin)
                    SyrexLog.i("CTRL", "pin definido")
                } catch (e: Exception) {
                    Log.w(TAG, "setpin: ${e.message}")
                }
            }
            "keepawake" -> {
                when (mode) {
                    "on" -> settings.keepAwakeAtivo = true
                    "off" -> settings.keepAwakeAtivo = false
                    else -> settings.keepAwakeAtivo = !settings.keepAwakeAtivo
                }
                atualizarWakeLock()
                SyrexLog.i("KEEP_AWAKE", "keepawake=${settings.keepAwakeAtivo} (mode=$mode)")
            }

            // ════════════════════════════════════════════════
            // v2.2 PONTO 6 — cancelar_numero
            // Procura pedidos por NÚMERO (não por ref longa).
            // Tolera formatações: 258..., +258..., 84..., etc.
            // ════════════════════════════════════════════════
            "cancelar_numero" -> {
                val numeroAlvo = obj.get("numero")?.asString ?: ""
                val mbFiltro = obj.get("mb")?.asInt ?: 0
                val simFiltro = obj.get("sim")?.asString ?: ""

                if (numeroAlvo.isBlank()) {
                    Log.w(TAG, "cancelar_numero: numero vazio")
                    return
                }

                Log.i(TAG, "🛑 cancelar_numero=$numeroAlvo mb=$mbFiltro sim=$simFiltro")
                SyrexLog.w("CTRL", "cancelar_numero=$numeroAlvo")

                // Normaliza número (só dígitos) e tolera prefixos
                fun matchNumero(a: String, b: String): Boolean {
                    val ca = a.filter { it.isDigit() }
                    val cb = b.filter { it.isDigit() }
                    if (ca.isBlank() || cb.isBlank()) return false
                    if (ca == cb) return true
                    val sa = if (ca.startsWith("258")) ca.substring(3) else ca
                    val sb = if (cb.startsWith("258")) cb.substring(3) else cb
                    if (sa == sb) return true
                    return ca.takeLast(9) == cb.takeLast(9)
                }

                // 1) Procurar na filaLocal
                val refsNaFila = mutableSetOf<String>()
                for (json in filaLocal.listarJson()) {
                    try {
                        val o = JSONObject(json)
                        val numeroRef = o.optString("numero", "")
                        val mbRef = o.optInt("mb", 0)
                        val simRef = o.optString("sim", "")
                        val refRef = o.optString("ref", "")
                        if (refRef.isBlank()) continue
                        if (!matchNumero(numeroRef, numeroAlvo)) continue
                        if (mbFiltro > 0 && mbRef != mbFiltro) continue
                        if (simFiltro.isNotBlank() && simRef != simFiltro) continue
                        refsNaFila.add(refRef)
                    } catch (e: Exception) {
                        Log.w(TAG, "parse ref fila: ${e.message}")
                    }
                }

                // 2) Procurar no PedidoStore
                val statusPendente = setOf(
                    Pedido.Status.PENDENTE,
                    Pedido.Status.RESERVADO,
                    Pedido.Status.INICIANDO,
                    Pedido.Status.PROCESSANDO,
                    Pedido.Status.AGUARDA_CREDITO,
                    Pedido.Status.INDETERMINADO
                )
                val refsHistorico = pedidos.todos().filter { p ->
                    p.status in statusPendente &&
                    matchNumero(p.numero, numeroAlvo) &&
                    (mbFiltro == 0 || p.mb == mbFiltro) &&
                    (simFiltro.isBlank() || p.sim == simFiltro)
                }.map { it.ref }

                val refsCancelar = (refsNaFila + refsHistorico).distinct()

                if (refsCancelar.isEmpty()) {
                    Log.i(TAG, "cancelar_numero: nenhum match para $numeroAlvo")
                    SyrexLog.i("CTRL", "cancelar_numero: sem match $numeroAlvo")
                    return
                }

                for (ref in refsCancelar) {
                    filaLocal.remover(ref)
                    val pOrig = pedidos.porRef(ref)
                    pedidos.actualizarStatus(ref, Pedido.Status.ERRO, "Cancelado por número ($numeroAlvo)")

                    try {
                        val body = JsonObject().apply {
                            addProperty("token", settings.tokenEfetivo())
                            addProperty("ref", ref)
                            addProperty("status", "ERRO")
                            addProperty("estado", "CANCELADO_NUMERO")
                            addProperty("sim", pOrig?.sim ?: "0")
                            addProperty("numero", pOrig?.numero ?: numeroAlvo)
                            addProperty("mb", pOrig?.mb ?: 0)
                            addProperty("tentativa", pOrig?.tentativa ?: 1)
                            addProperty("erro_motivo", "cancelado_numero")
                            addProperty("device_id", settings.deviceId)
                            pedidos.atribuicao(ref)?.let { addProperty("assignment_id", it) }
                            pedidos.execucao(ref)?.let { addProperty("execution_id", it) }
                            addProperty("timestamp", System.currentTimeMillis() / 1000)
                        }
                        enfileirarCallbackDuravel(ref, body)
                        if (NetworkGate.refresh()) {
                            val resp = withContext(Dispatchers.IO) {
                                ApiClient.get(settings.botUrl).transferiste(body)
                            }
                            if (resp.isSuccessful) {
                                removerCallbackDuravel(ref, body)
                            } else {
                                SyrexLog.w("CB", "cancelar_numero HTTP ${resp.code()} — fica na fila $ref")
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "cancelar_numero callback $ref: ${e.message}")
                    }
                }

                // ANTI-DUPLICAÇÃO: cancelar USSD ativo ANTES de libertar busy
                val cancelarAtivo = synchronized(this@ExecutorService) {
                    refsCancelar.contains(refAtual)
                }
                if (cancelarAtivo) {
                    transferEngine.cancelarOperacaoAtual("cancelar_numero_$numeroAlvo")
                    try { com.meganet.syrex.ussd.UssdScreen.fecharUssdSeguro { } } catch (_: Exception) {}
                    synchronized(this@ExecutorService) {
                        busy = false
                        transferenciaEmCurso = false
                        estadoAtual = "LIVRE (cancelado)"
                        refAtual = ""
                    }
                }

                actualizarNotificacao()
                Log.i(TAG, "🛑 cancelar_numero=$numeroAlvo — ${refsCancelar.size} cancelado(s)")
                SyrexLog.i("CTRL", "cancelar_numero=$numeroAlvo total=${refsCancelar.size}")
            }


            else -> Log.w(TAG, "control desconhecido: $action")
        }
    }

    private var ultimaAutoRetomada = 0L

    private suspend fun verificarAutoRetomadaRede() {
        if (!settings.pausaOperacional) return
        if (settings.pausaOperacionalMotivo != "erro_rede_mmi") return

        val agora = System.currentTimeMillis()
        if (agora - ultimaAutoRetomada < 60_000L) return
        if (!NetworkGate.refresh()) return

        ultimaAutoRetomada = agora
        SyrexLog.i("AUTO_RETOMADA", "rede voltou — a retomar fila (motivo=erro_rede_mmi)")
        Log.i(TAG, "🔄 auto-retomada: rede ok, a limpar pausa de erro_rede_mmi")

        settings.limparPausaOperacional()
        settings.servicoPausado = false
        filaLocal.retomar()
        actualizarNotificacao()

        if (!busy && !transferenciaEmCurso) {
            filaLocalJob?.cancel()
            iniciarProcessadorFilaLocal()
        }
    }

    // ============================================================
    // WATCHDOGS
    // ============================================================
    private fun iniciarAntiTravamentoWatchdog() {
        antiTravamentoJob?.cancel()
        antiTravamentoJob = scope.launch {
            Log.i(TAG, "Watchdog anti-travamento iniciado")
            while (isActive && isRunning) {
                delay(ANTI_TRAVAMENTO_INTERVAL_MS)
                if (!isRunning) break

                try {
                    val agora = System.currentTimeMillis()
                    val LIMITE_MS = 4 * 60 * 1000L

                    val travados = pedidos.todos().filter {
                        (it.status == Pedido.Status.PROCESSANDO ||
                         it.status == Pedido.Status.INICIANDO) &&
                        it.processandoDesde > 0L &&
                        (agora - it.processandoDesde) > LIMITE_MS
                    }

                    for (p in travados) {
                        val tempoMin = (agora - p.processandoDesde) / 60_000L
                        val motivo = "Travado em ${p.status.name} há ${tempoMin}min. " +
                            "Forçado para INDETERMINADO pelo watchdog."

                        pedidos.actualizarStatus(p.ref, Pedido.Status.INDETERMINADO, motivo)
                        SyrexLog.w("WATCHDOG", "INDETERMINADO forçado ref=${p.ref} (${tempoMin}min)")
                        Log.w(TAG, "⏱ Watchdog: ${p.ref} travado há ${tempoMin}min → INDETERMINADO")

                        retryCounterMemoria.remove(p.ref)
                        ultimoMotivoMemoria.remove(p.ref)

                        // v2.1 — FIX CRÍTICO:
                        // Se o `runTransfer` ficou pendurado (onDone nunca
                        // chamado), `transferenciaEmCurso = true` e `busy = true`
                        // ficam para sempre, bloqueando o processor de fila local.
                        // Como o watchdog está a forçar INDETERMINADO, é sinal
                        // claro de que o motor está travado — libertar.
                        synchronized(this@ExecutorService) {
                            if (transferenciaEmCurso || busy) {
                                Log.w(TAG, "⏱ Watchdog: a libertar busy/transferenciaEmCurso travados")
                                transferenciaEmCurso = false
                                busy = false
                                estadoAtual = "LIVRE (watchdog)"
                                refAtual = ""
                            }
                        }

                        try {
                            enviarAlertaIndeterminado(
                                ref = p.ref, numero = p.numero, mb = p.mb, sim = p.sim,
                                motivo = motivo, origem = "watchdog",
                                tipoPacote = p.tipoPacote.name,
                                produtoId = p.produtoId, precoMT = p.precoMT
                            )
                        } catch (e: Exception) {
                            Log.w(TAG, "Alerta watchdog falhou: ${e.message}")
                        }
                    }

                    if (travados.isNotEmpty()) actualizarNotificacao()

                    // v3.3 — Watchdog PENDENTE estagnado (retry perdido)
                    // Se um pedido ficou em PENDENTE com tentativas >= maxRetries
                    // sem progredir há > 5 min, forçar ERRO + callback.
                    val pendentesEstagnados = pedidos.todos().filter { p ->
                        p.status == Pedido.Status.PENDENTE &&
                            p.tentativas >= settings.appMaxRetries &&
                            p.processandoDesde == 0L &&
                            (agora - p.criadoEm) > 5 * 60 * 1000L
                    }
                    for (p in pendentesEstagnados) {
                        val motivo = "Retry perdido — forçado ERRO pelo watchdog"
                        SyrexLog.w("WATCHDOG", "PENDENTE estagnado ref=${p.ref} → ERRO")
                        Log.w(TAG, "⏱ Watchdog: ${p.ref} PENDENTE há >5min → ERRO")

                        pedidos.marcarErroComTexto(
                            p.ref, "retry_perdido",
                            "Pedido ficou em PENDENTE (tentativas=${p.tentativas})",
                            p.tentativas, false
                        )
                        try {
                            com.meganet.syrex.util.FalhaNotifier.notificar(
                                applicationContext, p.ref,
                                "retry_perdido",
                                "Pedido estagnado em PENDENTE"
                            )
                        } catch (_: Exception) {}

                        // Forçar callback
                        try {
                            val r = TransferResult("ERRO", "FALHA", p.sim,
                                "retry_perdido", 0, null, "")
                            val reqCallback = TransferRequest(
                                ref = p.ref, numero = p.numero, mb = p.mb,
                                preferredSim = p.sim, tentativa = p.tentativa,
                                tipoPacote = p.tipoPacote,
                                produtoId = p.produtoId, precoMT = p.precoMT
                            )
                            enviarCallbackComFila(reqCallback, r)
                        } catch (_: Exception) {}
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "AntiTravamentoWatchdog: ${e.message}")
                }
            }
        }
    }

    private fun iniciarWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive && isRunning) {
                // v2.1: 15s (era 30s) — reconnect WS mais rápido após morte silenciosa
                delay(WATCHDOG_INTERVAL_MS)

                // 3.7 · E — se o motivo foi falhas e há 10 min sem falhas novas,
                // levanta a pausa por si. Não fica à espera do operador.
                try {
                    if (settings.pausaOperacional &&
                        settings.pausaOperacionalMotivo.startsWith("falhas_") &&
                        settings.pausaOperacionalDesde > 0L &&
                        System.currentTimeMillis() - settings.pausaOperacionalDesde > JANELA_FALHAS_MS
                    ) {
                        synchronized(falhasRecentes) {
                            val agora2 = System.currentTimeMillis()
                            while (falhasRecentes.isNotEmpty() && agora2 - falhasRecentes.first() > JANELA_FALHAS_MS) {
                                falhasRecentes.removeFirst()
                            }
                            if (falhasRecentes.isEmpty()) {
                                settings.limparPausaOperacional()
                                settings.servicoPausado = false
                                falhasSeguidas = 0
                                SyrexLog.i("PAUSA", "levantada — 10 min sem falhas")
                                Log.i(TAG, "Pausa automática levantada (10 min limpos)")
                                actualizarNotificacao()
                                filaLocal.retomar()
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "levantar pausa falhas: ${e.message}")
                }

                if (settings.resetContadoresDiarioSeNecessario()) {
                    stats.resetSeNovoDia()
                    SyrexLog.i("SVC", "🌅 Novo dia — contadores SIM1/SIM2 e estatísticas resetados (watchdog)")
                    Log.i(TAG, "Contadores e estatísticas resetados automaticamente (novo dia)")
                    // Limpa pausa de limite diário automaticamente para retoma 24/7 sem intervenção manual
                    if (ehPausaApenasLimiteMb()) {
                        settings.limparPausaOperacional()
                        settings.servicoPausado = false
                        filaLocal.retomar()
                        SyrexLog.i("PAUSA", "🌅 Pausa de limite diário limpa automaticamente (novo dia)")
                    }
                    // v3.0 — Retomar pedidos AGUARDA_LIMITE (contadores já resetaram)
                    try {
                        val aguardando = pedidos.todos().filter {
                            it.status == Pedido.Status.AGUARDA_LIMITE
                        }
                        if (aguardando.isNotEmpty()) {
                            SyrexLog.i("LIMITE", "Retomando " + aguardando.size + " pedidos AGUARDA_LIMITE")
                            for (p in aguardando) {
                                pedidos.actualizarStatus(p.ref, Pedido.Status.PENDENTE,
                                    "reset_diario")
                                val jsonRetoma = JsonObject().apply {
                                    addProperty("acao", "transferir")
                                    addProperty("ref", p.ref)
                                    addProperty("numero", p.numero)
                                    addProperty("mb", p.mb)
                                    addProperty("sim", p.sim)
                                    addProperty("tentativa", if (paidRef(p.ref)) 1 else RetryPolicy.calcularTentativaJson(maxOf(p.tentativa, p.tentativas)))
                                    addProperty("tipoPacote", p.tipoPacote.name)
                                    addProperty("produtoId", p.produtoId)
                                    addProperty("precoMT", p.precoMT)
                                }
                                filaLocal.adicionar(jsonRetoma.toString())
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Retomar AGUARDA_LIMITE: " + e.message)
                    }
                    actualizarNotificacao()
                }

                // Troca de cartão SIM: reseta automaticamente o contador desse SIM.
                try {
                    com.meganet.syrex.data.SimCardTracker.verificarTroca(applicationContext)
                } catch (_: Exception) {
                }

                if (!SyrexAccessibilityService.isEnabled()) {
                    Log.w(TAG, "Acessibilidade OFF detectada")
                    tts.falar(VoiceEvent.ACESSIBILIDADE_OFF)
                }

                atualizarWakeLock()

                try {
                    com.meganet.syrex.util.AlertaNotifier.verificarLicenca(applicationContext)
                } catch (_: Exception) {
                }

                if (settings.usaWebSocket()) {
                    val ws = webSocket
                    if (ws != null && !ws.isOnline && !ws.isConnectingOrReconnecting &&
                        settings.botUrl.isNotEmpty() && NetworkGate.isOnline
                    ) {
                        Log.i(TAG, "Watchdog: WS offline (estado=${ws.estado}) — reconnect")
                        SyrexLog.i("WS", "watchdog reconnect estado=${ws.estado}")
                        ws.connect(settings.botUrl, settings.tokenEfetivo(), settings.deviceId)
                    }
                }

                restaurarPagosSeguros025()
                verificarPedidosAguardaCredito()
                // 3.8 · A4 — o mesmo watchdog, mas acordado pelo gatilho quando o
                // saldo muda: nada de esperar 15 s (ou o reinício do serviço).
                try {
                    kotlinx.coroutines.withTimeoutOrNull(60_000L) { gatilhoCredito.receive() }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    // sem novidades — segue o ciclo normal
                } catch (e: Exception) {
                    Log.w(TAG, "gatilho crédito: ${e.message}")
                }
                verificarPausaSaldoAutomatica()
                verificarAutoRetomadaRede()

                actualizarNotificacao()
            }
        }
    }

    /**
     * v2.2 — Auto-retomada da pausa por saldo insuficiente.
     *
     * Quando a pausa foi activada com motivo `saldo_mb_insuficiente_*`,
     * o app retoma sozinho quando o saldo chega (via SMS do operador ou
     * consulta USSD). Evita que o admin tenha de fazer reset manual.
     *
     * NÃO retoma pausas de `limite_contadores` (essas precisam de reset
     * explícito — o admin tem de trocar cartões).
     */
    private suspend fun verificarPausaSaldoAutomatica() {
        try {
            val motivoOp = settings.pausaOperacionalMotivo
            val pausaOpSaldo = settings.pausaOperacional &&
                (motivoOp.startsWith("saldo_mb_insuficiente") || motivoOp == "saldo_insuficiente")
            val pausaFilaSaldo = filaLocal.estaPausada() && filaLocal.motivoPausa().startsWith("saldo_")
            if (!pausaOpSaldo && !pausaFilaSaldo) return

            val balanceStore = transferEngine.balanceStore()
            val sim1 = balanceStore.get("1").mb ?: 0
            val sim2 = balanceStore.get("2").mb ?: 0

            // Retoma se algum SIM ou a soma (split) tiver pelo menos 100 MB
            val MIN_MB = 100
            if (sim1 >= MIN_MB || sim2 >= MIN_MB || (sim1 + sim2) >= MIN_MB) {
                SyrexLog.i("AUTO_RETOMADA", "saldo disponível (SIM1=$sim1 SIM2=$sim2) — retomando fila")
                Log.i(TAG, "🔄 Auto-retomada: saldo disponível (SIM1=$sim1 SIM2=$sim2)")
                if (pausaOpSaldo) {
                    settings.limparPausaOperacional()
                    settings.servicoPausado = false
                }
                if (filaLocal.estaPausada()) {
                    filaLocal.retomar()
                }
                actualizarNotificacao()
            }
        } catch (e: Exception) {
            Log.w(TAG, "verificarPausaSaldoAutomatica: ${e.message}")
        }
    }

    // 3.8 · A3 — pedir uma verificação já (sem esperar pelo watchdog de 15 s).
    // Chamado quando o saldo muda (SMS, *100#, carregamento manual) e ao arrancar.
    private val gatilhoCredito = kotlinx.coroutines.channels.Channel<Unit>(
        kotlinx.coroutines.channels.Channel.CONFLATED
    )

    fun pedirVerificacaoCredito(motivo: String = "") {
        try {
            if (motivo.isNotBlank()) SyrexLog.i("CREDITO", "verificar agora ($motivo)")
            gatilhoCredito.trySend(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "pedirVerificacaoCredito: ${e.message}")
        }
    }

    private suspend fun retomarCredito(p: Pedido, simPodePagar: String) {
        val json = JsonObject().apply {
            addProperty("acao", "transferir")
            addProperty("ref", p.ref)
            addProperty("numero", p.numero)
            addProperty("mb", p.mb)
            addProperty("sim", simPodePagar)
            addProperty("tentativa", p.tentativa)
            addProperty("tipoPacote", p.tipoPacote.name)
            addProperty("produtoId", p.produtoId)
            addProperty("precoMT", p.precoMT)
        }

        processarPedidoJson(json, origem = "retomada_credito")
    }

    private suspend fun verificarPedidosAguardaCredito() {
        try {
            val emEspera = pedidos.pendentesCredito()
            if (emEspera.isEmpty()) return
            // 3.8 · A3 — antes era `if (busy) return`: se o motor estivesse ocupado
            // no instante do saldo novo, a retoma só acontecia 15 s depois (ou nunca,
            // se o watchdog reiniciasse). Agora espera que fique livre e segue.
            var espera = 0
            while (busy && isRunning && espera < 30) {
                kotlinx.coroutines.delay(500L)
                espera++
            }
            if (busy) return

            val balanceStore = transferEngine.balanceStore()

            for (p in emEspera) {
                if (!isRunning) return
                if (p.ref in filaLocal.retidos() || pedidos.devolvido(p.ref) || bloqueadoOperacional(p.tipoPacote)) continue

                val outroSim = if (p.sim == "2") "1" else "2"
                val isCompra = p.tipoPacote != TipoPacote.DIARIO || (!paidRef(p.ref) && p.precoMT > 0)

                // C4: em TRANSFER_MT o valor necessário está em p.mb (p.precoMT é 0!)
                val valorNecessarioMt = if (p.tipoPacote == TipoPacote.TRANSFER_MT) {
                    p.mb.toFloat()
                } else {
                    p.precoMT.toFloat()
                }

                // SKYBYTE_SIM1_CREDIT_RESUME_V1
                val simPodePagar: String? = if (paidRef(p.ref)) {
                    fun cabe(sim: String): Boolean = if (p.tipoPacote == TipoPacote.DIARIO) contador.podeTransferir(sim) && (balanceStore.get(sim).mb ?: -1) >= p.mb else p.precoMT > 0 && (balanceStore.get(sim).mt ?: -1f) >= p.precoMT.toFloat()
                    when { cabe("1") -> "1"; cabe("2") -> "2"; else -> null }
                } else if (com.meganet.syrex.util.TenantSim1Policy.isControlled(p.ref)) {
                    if ((balanceStore.get("1").mb ?: 0) >= p.mb && contador.countSim1() < contador.limiteSim1()) "1" else null
                } else if (isCompra) {
                    val saldoPrefMT = balanceStore.get(p.sim).mt ?: 0f
                    val saldoOutroMT = balanceStore.get(outroSim).mt ?: 0f
                    when {
                        valorNecessarioMt > 0f && saldoPrefMT >= valorNecessarioMt -> p.sim
                        valorNecessarioMt > 0f && saldoOutroMT >= valorNecessarioMt -> outroSim
                        else -> null
                    }
                } else {
                    val saldoPrefMB = balanceStore.get(p.sim).mb ?: 0
                    val saldoOutroMB = balanceStore.get(outroSim).mb ?: 0
                    when {
                        p.mb > 0 && saldoPrefMB >= p.mb -> p.sim
                        p.mb > 0 && saldoOutroMB >= p.mb -> outroSim
                        else -> null
                    }
                }

                // 3.8 · A2 — se nenhum SIM cobre o TOTAL mas os dois juntos cobrem,
                // reparte (mínimo 100 MB por fatia). Antes o pedido ficava em
                // espera para sempre mesmo com saldo suficiente para repartir.
                if (simPodePagar == null && !isCompra &&
                    !paidRef(p.ref) && !com.meganet.syrex.util.TenantSim1Policy.isControlled(p.ref)
                ) {
                    val planoRepartir = com.meganet.syrex.data.SplitPlanner.planejarDiario(
                        p.mb,
                        contador.buildCapabilities("1", balanceStore),
                        contador.buildCapabilities("2", balanceStore),
                        p.sim
                    )
                    if (planoRepartir is com.meganet.syrex.data.SplitPlanner.Plan.Split) {
                        SyrexLog.i("CREDITO", "retomar repartido ref=" + p.ref + " " +
                            planoRepartir.parts.joinToString(",") { "SIM" + it.sim + "=" + it.mb + "MB" })
                        Log.i(TAG, "Saldo reposto com repartição — retomar ${p.ref}")
                        // Voltar pelo mesmo planeamento e autorização de um pedido normal.
                        retomarCredito(p, p.sim)
                        return
                    }
                }

                if (simPodePagar == null) continue

                val descricao = if (isCompra) {
                    val s = if (simPodePagar == p.sim) balanceStore.get(p.sim).mt
                            else balanceStore.get(outroSim).mt
                    "MT=${s ?: 0f} >= $valorNecessarioMt"
                } else {
                    val s = if (simPodePagar == p.sim) balanceStore.get(p.sim).mb
                            else balanceStore.get(outroSim).mb
                    "MB=${s ?: 0} >= ${p.mb}"
                }

                Log.i(TAG, "Saldo reposto em SIM$simPodePagar ($descricao) - retomar ${p.ref}")
                SyrexLog.i("CREDITO",
                    "retomar ref=${p.ref} sim=$simPodePagar " +
                        "tipo=${if (isCompra) "compra" else "transf"} $descricao")

                if (filaLocal.estaPausada()) {
                    val motivo = filaLocal.motivoPausa()
                    if (motivo.startsWith("saldo_")) {
                        SyrexLog.i("FILA", "Retomando fila pausada por saldo: $motivo")
                        filaLocal.retomar()
                    }
                }

                retomarCredito(p, simPodePagar)
                return
            }
        } catch (e: Exception) {
            Log.w(TAG, "verificarPedidosAguardaCredito: ${e.message}")
        }
    }

    // ============================================================
    // KEEP AWAKE
    // ============================================================
    private fun atualizarWakeLock() {
        try {
            if (!isRunning || !settings.keepAwakeAtivo) {
                libertarWakeLock()
                return
            }
            if (settings.keepAwakeSoComCorrente && !estaACarregar()) {
                libertarWakeLock()
                return
            }
            adquirirWakeLock()
        } catch (e: Exception) {
            Log.w(TAG, "atualizarWakeLock: ${e.message}")
        }
    }

    private fun estaACarregar(): Boolean {
        return try {
            val bm = getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
            bm.isCharging
        } catch (_: Exception) { false }
    }

    private fun adquirirWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Syrex::ExecutorWakeLock")
            wl.setReferenceCounted(false)
            wl.acquire(24 * 60 * 60 * 1000L)
            wakeLock = wl
        } catch (e: Exception) {
            Log.w(TAG, "adquirirWakeLock: ${e.message}")
            return
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val wf = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Syrex::ExecutorWifiLock")
            wf.setReferenceCounted(false)
            wf.acquire()
            wifiLock = wf
        } catch (e: Exception) {
            Log.w(TAG, "adquirirWifiLock: ${e.message}")
        }
        SyrexLog.i("KEEP_AWAKE", "WakeLock + WifiLock adquiridos")
    }

    private fun libertarWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                SyrexLog.i("KEEP_AWAKE", "WakeLock libertado")
            }
        } catch (e: Exception) {
            Log.w(TAG, "libertarWakeLock: ${e.message}")
        }
        try {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
                SyrexLog.i("KEEP_AWAKE", "WifiLock libertado")
            }
        } catch (e: Exception) {
            Log.w(TAG, "libertarWifiLock: ${e.message}")
        }
        wakeLock = null
        wifiLock = null
    }

    // ============================================================
    // NOTIFICAÇÃO
    // ============================================================
    private fun criarCanalNotificacao() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val canal = NotificationChannel(
            CHANNEL_ID, "Syrex Executor", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Notificação do motor Syrex"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(canal)
    }

    private fun construirNotificacao(): Notification {
        val abrirIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val abrirPI = PendingIntent.getActivity(
            this, 0, abrirIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val desligarIntent = Intent(this, ExecutorActionReceiver::class.java).apply {
            action = ExecutorActionReceiver.ACTION_DESLIGAR
        }
        val desligarPI = PendingIntent.getBroadcast(
            this, 1, desligarIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pausadoOp = settings.pausaOperacional
        val pausado = settings.servicoPausado || pausadoOp
        val god = settings.godModeAtivo
        val filaN = CallbackQueue.tamanho()
        val filaLocalN = filaLocal.tamanho()
        val ocupado = busy
        val retidos = filaLocal.retidos().size
        val rede = when {
            !NetworkGate.isOnline -> "OFFLINE · envios suspensos"
            retidos > 0 && !ocupado -> "A validar com o bot: $retidos"
            else -> "NET✓"
        }
        val modo = when (settings.modoEntrega) {
            SyrexSettings.ENTREGA_WS -> "WS"
            SyrexSettings.ENTREGA_POLL -> "Poll"
            else -> "Auto"
        }

        // v2.1: inclui idade da ligação WS (detecta conexões "velhas" suspeitas)
        val wsInfo = run {
            val ws = webSocket
            if (ws != null && ws.isOnline) {
                val ageSec = ws.ageMs / 1000
                "WS✓ ${if (ageSec < 60) "${ageSec}s" else "${ageSec / 60}min"}"
            } else {
                wsEstado
            }
        }

        val titulo = when {
            god -> "🔑 Syrex — MODO DEUS"
            pausadoOp -> "⏸ Syrex — SEM CARTÃO / LIMITE"
            pausado -> "⏸ Syrex — Pausado"
            ocupado && filaN > 0 -> "🔄 Syrex — a enviar $filaN callback(s)"
            ocupado -> "⚙ Syrex — a processar"
            else -> "🔵 Syrex — ACTIVO"
        }
        val desde = settings.ultimoServicoInicio
        val tempo = if (desde > 0) Formatters.duracao(desde) else "—"
        val linha1 = "${settings.deviceId} | $tempo | $wsInfo | $rede | $modo"
        val linha2 = "SIM1: ${contador.countSim1()}/${contador.limiteSim1()}  " +
            "SIM2: ${contador.countSim2()}/${contador.limiteSim2()}"
        val linha3 = buildString {
            if (filaLocalN > 0) append("\n📋 $filaLocalN pedido(s) na fila local")
            if (filaN > 0) append("\n📤 $filaN callback(s) pendentes")
            if (pausadoOp) append("\n⚠️ ${settings.pausaOperacionalMotivo.ifBlank { "pausa" }} — Reset contadores")
            if (pausado && settings.agendamentoAtivo && !pausadoOp) {
                append("\nPausado. Retoma às ${settings.horaLigar}")
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(titulo)
            .setContentText(linha1)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$linha1\n$linha2$linha3"))
            .setSmallIcon(R.drawable.ic_voice_on)
            .setContentIntent(abrirPI)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "⏸ Desligar", desligarPI)
            .build()
    }

    private fun actualizarNotificacao() {
        if (!isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, construirNotificacao())
    }
}
