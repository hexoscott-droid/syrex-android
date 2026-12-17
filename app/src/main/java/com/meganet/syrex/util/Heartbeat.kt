// app/src/main/java/com/meganet/syrex/util/Heartbeat.kt
package com.meganet.syrex.util

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import com.google.gson.JsonObject
import com.meganet.syrex.api.ApiClient
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.ussd.SyrexAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * v2.4 — Heartbeat periódico para o bot.
 *
 * A cada [INTERVALO_MS] envia um POST a `/api/syrex/heartbeat` com o estado
 * actual do device. Bot guarda o último por device + histórico dos últimos 100.
 *
 * Serve para:
 *   - Detectar device silencioso (motor ligado mas sem heartbeat)
 *   - Diagnóstico remoto ("o que está a fazer?")
 *   - Alertar admin automaticamente quando:
 *       • pedidos_processando > 0 por > 3min
 *       • ultimo_erro mudou 3× em 10min
 *
 * Não bloqueia. Falhas são silenciosas (heartbeat é efémero — não vale a
 * pena enfileirar; o próximo ciclo resolve).
 */
object Heartbeat {

    private const val TAG = "SyrexHeartbeat"
    private const val INTERVALO_MS = 5000L      // 60s
    private const val INTERVALO_RETRY_MS = 10000L // 2min se falhou
    private const val TIMEOUT_MS = 10_000L         // 10s POST

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: kotlinx.coroutines.Job? = null
    private var appCtx: Context? = null
    private var settings: SyrexSettings? = null
    private var contador: ContadorStore? = null
    private var pedidos: PedidoStore? = null
    private var filaLocal: FilaLocalStore? = null

    @Volatile private var ultimoSucesso = 0L
    @Volatile private var ultimoErro = ""
    private val totalEnvios = AtomicLong(0)
    private val totalFalhas = AtomicLong(0)

    fun start(
        context: Context,
        s: SyrexSettings,
        c: ContadorStore,
        p: PedidoStore,
        f: FilaLocalStore
    ) {
        if (job?.isActive == true) {
            Log.d(TAG, "já em curso")
            return
        }
        appCtx = context.applicationContext
        settings = s
        contador = c
        pedidos = p
        filaLocal = f

        job = scope.launch {
            Log.i(TAG, "iniciado (intervalo=${INTERVALO_MS}ms)")
            // Primeiro heartbeat em 5s (dá tempo do serviço arrancar)
            delay(5_000L)
            while (isActive) {
                val proximoDelay = try {
                    enviar()
                    INTERVALO_MS
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "erro: ${e.message}")
                    ultimoErro = e.message?.take(200) ?: "erro"
                    totalFalhas.incrementAndGet()
                    INTERVALO_RETRY_MS
                }
                delay(proximoDelay)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        Log.i(TAG, "parado (envios=${totalEnvios.get()} falhas=${totalFalhas.get()})")
    }

    fun ultimoEnvioAgoraMs(): Long {
        if (ultimoSucesso <= 0L) return -1L
        return System.currentTimeMillis() - ultimoSucesso
    }

    fun ultimoEnvioTs(): Long = ultimoSucesso
    fun ultimoErroTexto(): String = ultimoErro
    fun totalEnviosOk(): Long = totalEnvios.get()
    fun totalEnviosFalha(): Long = totalFalhas.get()

    fun resumoEstado(): String {
        val age = ultimoEnvioAgoraMs()
        if (age < 0L) {
            return if (ultimoErro.isNotBlank()) "Sem envio ($ultimoErro)" else "Ainda sem envio"
        }
        val seg = age / 1000L
        val idadeTxt = when {
            seg < 60L -> "há ${seg}s"
            seg < 3600L -> "há ${seg / 60L}min"
            else -> "há ${seg / 3600L}h"
        }
        return if (ultimoErro.isNotBlank()) "Último OK $idadeTxt · aviso: ${ultimoErro.take(32)}"
        else "OK $idadeTxt (#${totalEnvios.get()})"
    }

    /**
     * Heartbeat extra não bloqueante: enviar após cada transferência ou
     * consulta de saldo (tipo = "saldo") e logo após ligar o WebSocket.
     */
    fun enviarAgora(
        context: Context,
        s: SyrexSettings,
        c: ContadorStore,
        p: PedidoStore,
        f: FilaLocalStore,
        tipo: String = ""
    ) {
        val ctx = context.applicationContext
        appCtx = ctx
        settings = s
        contador = c
        pedidos = p
        filaLocal = f
        scope.launch {
            try {
                val url = s.botUrl.trim()
                if (url.isEmpty() || s.tokenEfetivo().isEmpty() || s.deviceId.isEmpty()) return@launch
                val body = buildBody(ctx, s)
                if (tipo.isNotBlank()) body.addProperty("tipo", tipo)
                val resp = withContext(Dispatchers.IO) { ApiClient.get(url).heartbeat(body) }
                if (resp.isSuccessful) {
                    ultimoSucesso = System.currentTimeMillis()
                    ultimoErro = ""
                    totalEnvios.incrementAndGet()
                    if (url == s.botUrl) aplicarLicencaDoResposta(resp.body(), ctx, s)
                } else {
                    totalFalhas.incrementAndGet()
                    ultimoErro = "HTTP ${resp.code()}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                totalFalhas.incrementAndGet()
                ultimoErro = e.message?.take(200) ?: "erro"
            }
        }
    }

    /**
     * Dispara um heartbeat imediato (ex.: botão Sync / Diagnóstico) e devolve
     * Pair(sucesso, mensagem com latência em ms).
     */
    suspend fun forcarAgora(
        ctx: Context,
        s: SyrexSettings,
        c: ContadorStore,
        p: PedidoStore,
        f: FilaLocalStore
    ): Pair<Boolean, String> {
        appCtx = ctx.applicationContext
        settings = s
        contador = c
        pedidos = p
        filaLocal = f

        val url = s.botUrl.trim()
        val token = s.tokenEfetivo()
        val deviceId = s.deviceId
        if (url.isEmpty() || deviceId.isEmpty()) {
            return false to "URL do bot ou Device ID em falta"
        }
        if (token.isEmpty()) {
            return false to "Token não configurado"
        }

        val t0 = System.currentTimeMillis()
        return try {
            val body = buildBody(ctx.applicationContext, s)
            val resp = withContext(Dispatchers.IO) {
                ApiClient.get(url).heartbeat(body)
            }
            val latMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            if (resp.isSuccessful) {
                ultimoSucesso = System.currentTimeMillis()
                ultimoErro = ""
                totalEnvios.incrementAndGet()
                if (url == s.botUrl) aplicarLicencaDoResposta(resp.body(), ctx, s)
                true to "Bot OK em ${latMs}ms (HTTP ${resp.code()})"
            } else {
                totalFalhas.incrementAndGet()
                ultimoErro = "HTTP ${resp.code()}"
                false to "Bot respondeu HTTP ${resp.code()} (${latMs}ms)"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            totalFalhas.incrementAndGet()
            val msg = e.message?.take(120) ?: "sem ligação"
            ultimoErro = msg
            false to "Falha após ${latMs}ms: $msg"
        }
    }

    private suspend fun enviar() {
        val ctx = appCtx ?: return
        val s = settings ?: return

        val url = s.botUrl
        val token = s.tokenEfetivo()
        val deviceId = s.deviceId
        if (url.isEmpty() || token.isEmpty() || deviceId.isEmpty()) {
            ultimoErro = "config incompleta"
            throw Exception("config incompleta")
        }

        val body = buildBody(ctx, s)

        try {
            val resp = withContext(Dispatchers.IO) {
                ApiClient.get(url).heartbeat(body)
            }
            if (resp.isSuccessful) {
                ultimoSucesso = System.currentTimeMillis()
                ultimoErro = ""
                totalEnvios.incrementAndGet()
                if (url == s.botUrl) aplicarLicencaDoResposta(resp.body(), ctx, s)
                if (totalEnvios.get() % 10L == 0L) {
                    Log.d(TAG, "ok #${totalEnvios.get()}")
                }
            } else {
                ultimoErro = "HTTP ${resp.code()}"
                throw Exception("HTTP ${resp.code()}")
            }
        } catch (e: Exception) {
            totalFalhas.incrementAndGet()
            ultimoErro = e.message?.take(200) ?: "erro de rede"
            throw e
        }
    }

    /**
     * O heartbeat devolve `licenca` (device + tenant). Aplicar aqui mantém o
     * estado sincronizado sem pedidos extra — e sem bloquear se vier null.
     */
    private fun aplicarLicencaDoResposta(json: JsonObject?, ctx: Context, s: SyrexSettings) {
        s.devolverPedido = com.meganet.syrex.data.Devolucao.habilitada(json)
        if (json == null) return
        try {
            val lic = json.getAsJsonObject("licenca") ?: return
            com.meganet.syrex.license.LicenseManager(ctx, s).aplicarEstadoServidor(lic)
        } catch (_: Exception) {}
    }

    private fun buildBody(ctx: Context, s: SyrexSettings): JsonObject {
        val c = contador
        val p = pedidos
        val f = filaLocal

        val (processando, indeterminados, pendentes, totalPedidos) = contarPedidos(p)

        val body = JsonObject().apply {
            addProperty("token", s.tokenEfetivo())
            addProperty("device_id", s.deviceId)
            addProperty("execucao_segura_v1", true)
            addProperty("aguarda_autorizacao", f?.retidos()?.size ?: 0)
            addProperty("timestamp", System.currentTimeMillis())
            addProperty("motor_on", s.motorOn)
            addProperty("servico_pausado", s.servicoPausado)
            addProperty("pausa_motivo", s.pausaOperacionalMotivo.ifBlank { "" })
            addProperty("uptime_ms", if (s.ultimoServicoInicio > 0) System.currentTimeMillis() - s.ultimoServicoInicio else 0L)
            addProperty("accessibility", SyrexAccessibilityService.isEnabled())
            addProperty("online", NetworkGate.isOnline)
            addProperty("bateria", bateriaPct(ctx))
            addProperty("charging", estaACarregar(ctx))

            addProperty("fila_local", f?.tamanho() ?: 0)
            addProperty("callbacks_pendentes", CallbackQueue.tamanho() + com.meganet.syrex.util.PaidOutbox.size())

            addProperty("pedidos_processando", processando)
            addProperty("pedidos_indeterminados", indeterminados)
            addProperty("pedidos_pendentes", pendentes)
            addProperty("pedidos_total", totalPedidos)

            addProperty("count_sim1", c?.countSim1() ?: 0)
            addProperty("count_sim2", c?.countSim2() ?: 0)
            addProperty("limite_sim1", c?.limiteSim1() ?: 10)
            addProperty("limite_sim2", c?.limiteSim2() ?: 10)

            // SKYBYTE_EXECUTOR_CACHE_V1 — leitura local; nunca consulta USSD.
            val tenantBalanceStore = com.meganet.syrex.data.SimBalanceStore(ctx)
            val tenantSims = JsonObject()
            for (tenantSim in listOf("1", "2")) {
                val tenantBalance = tenantBalanceStore.get(tenantSim)
                tenantSims.add(tenantSim, JsonObject().apply {
                    addProperty("mb", tenantBalance.mb ?: -1)
                    addProperty("count", if (tenantSim == "1") c?.countSim1() ?: -1 else c?.countSim2() ?: -1)
                    addProperty("limit", if (tenantSim == "1") c?.limiteSim1() ?: -1 else c?.limiteSim2() ?: -1)
                })
            }
            add("executor_cache_v1", JsonObject().apply {
                addProperty("version", 1)
                add("sims", tenantSims)
            })
            // SKYBYTE_EXECUTOR_CACHE_V1_END
            // SKYBYTE_SIM1_HEARTBEAT_V1
            addProperty("executor_sim1_strict_v1", true)
            // SKYBYTE_SIM1_FAST_HEARTBEAT_V1
            addProperty("executor_sim1_credit_wait_v1", true)
            addProperty("executor_paid_multi_v1", true)

            // Estado do último pedido (para o bot saber se há stalling)
            val ultimo = try { p?.ultimos(1)?.firstOrNull() } catch (_: Exception) { null }
            if (ultimo != null) {
                addProperty("ultimo_ref", ultimo.ref)
                addProperty("ultimo_status", ultimo.status.name)
                addProperty("ultimo_mb", ultimo.mb)
                addProperty("ultimo_em", ultimo.criadoEm)
                val idadeSeg = (System.currentTimeMillis() - ultimo.criadoEm) / 1000
                addProperty("ultimo_idade_s", idadeSeg)
            }

            addProperty("ultimo_erro", ultimoErro.ifBlank { "" })
            addProperty("version", AppInfo.versaoApp(ctx))

            // ── Sintonia App <-> Bot (v3.5 — campos opcionais retrocompatíveis) ──
            try {
                val bStore = com.meganet.syrex.data.SimBalanceStore(ctx)
                val b1 = bStore.get("1")
                val b2 = bStore.get("2")
                addProperty("saldo_sim1_mb", b1.mb ?: -1)
                addProperty("saldo_sim2_mb", b2.mb ?: -1)
                if (b1.mt != null) addProperty("saldo_sim1_mt", b1.mt)
                if (b2.mt != null) addProperty("saldo_sim2_mt", b2.mt)
            } catch (_: Exception) {}

            try {
                if (p != null) {
                    val cal = java.util.Calendar.getInstance().apply {
                        set(java.util.Calendar.HOUR_OF_DAY, 0)
                        set(java.util.Calendar.MINUTE, 0)
                        set(java.util.Calendar.SECOND, 0)
                        set(java.util.Calendar.MILLISECOND, 0)
                    }
                    val inicioHoje = cal.timeInMillis
                    val hojeList = p.todos().filter { it.criadoEm >= inicioHoje }
                    val okHoje = hojeList.count { it.status == com.meganet.syrex.model.Pedido.Status.OK }
                    val failHoje = hojeList.count {
                        it.status == com.meganet.syrex.model.Pedido.Status.ERRO ||
                            it.status == com.meganet.syrex.model.Pedido.Status.INDETERMINADO
                    }
                    val mbHoje = hojeList
                        .filter { it.status == com.meganet.syrex.model.Pedido.Status.OK }
                        .sumOf { it.mb }
                    val fimHoje = okHoje + failHoje
                    val taxaPct = if (fimHoje > 0) (okHoje * 100 / fimHoje) else 100
                    val duracoes = hojeList.mapNotNull { x ->
                        val d = x.concluidoEm - x.criadoEm
                        if (x.status == com.meganet.syrex.model.Pedido.Status.OK && x.concluidoEm > x.criadoEm && d in 500L..600_000L) d else null
                    }
                    val mediaMs = if (duracoes.isNotEmpty()) duracoes.average().toLong() else 0L

                    addProperty("sucessos_hoje", okHoje)
                    addProperty("falhas_hoje", failHoje)
                    addProperty("mb_entregues_hoje", mbHoje)
                    addProperty("taxa_sucesso_pct", taxaPct)
                    addProperty("duracao_media_ms", mediaMs)

                    val ultimaFalha = hojeList
                        .filter {
                            it.status == com.meganet.syrex.model.Pedido.Status.ERRO ||
                                it.status == com.meganet.syrex.model.Pedido.Status.INDETERMINADO
                        }
                        .maxByOrNull { it.criadoEm }
                    if (ultimaFalha != null) {
                        val trad = ErrorTranslator.traduzirMotivoTexto(ultimaFalha.motivo)
                        addProperty("ultimo_motivo_humano", trad.ifBlank { ultimaFalha.motivo })
                        addProperty("ultimo_passo_falha", ultimaFalha.passoOndeFalhou)
                    }
                }
            } catch (_: Exception) {}

            try {
                addProperty("ws_estado", com.meganet.syrex.service.ExecutorService.wsEstado)
                addProperty("modelo", android.os.Build.MODEL ?: "")
                val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                if (am != null) {
                    val mi = android.app.ActivityManager.MemoryInfo()
                    am.getMemoryInfo(mi)
                    addProperty("memoria_livre_mb", mi.availMem / (1024L * 1024L))
                }
            } catch (_: Exception) {}
        }

        return body
    }

    private fun contarPedidos(p: PedidoStore?): Quadruple {
        if (p == null) return Quadruple(0, 0, 0, 0)
        return try {
            val todos = p.todos()
            var processando = 0
            var indeterminados = 0
            var pendentes = 0
            for (x in todos) {
                when (x.status) {
                    com.meganet.syrex.model.Pedido.Status.INICIANDO,
                    com.meganet.syrex.model.Pedido.Status.PROCESSANDO -> processando++
                    com.meganet.syrex.model.Pedido.Status.INDETERMINADO -> indeterminados++
                    com.meganet.syrex.model.Pedido.Status.PENDENTE,
                    com.meganet.syrex.model.Pedido.Status.RESERVADO,
                    com.meganet.syrex.model.Pedido.Status.AGUARDA_CREDITO,
                    com.meganet.syrex.model.Pedido.Status.AGUARDA_LIMITE -> pendentes++
                    else -> {}
                }
            }
            Quadruple(processando, indeterminados, pendentes, todos.size)
        } catch (_: Exception) {
            Quadruple(0, 0, 0, 0)
        }
    }

    private data class Quadruple(val a: Int, val b: Int, val c: Int, val d: Int)

    private fun bateriaPct(ctx: Context): Int {
        return try {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        } catch (_: Exception) { -1 }
    }

    private fun estaACarregar(ctx: Context): Boolean {
        return try {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            bm.isCharging
        } catch (_: Exception) { false }
    }
}
