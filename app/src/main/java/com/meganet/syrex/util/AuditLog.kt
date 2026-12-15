// app/src/main/java/com/meganet/syrex/util/AuditLog.kt
package com.meganet.syrex.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * v2.4 — Audit log persistente por dia (JSONL).
 *
 * Cada pedido gera 6-8 linhas ao longo do pipeline:
 *   CRIADO → ENFILEIRADO → RESERVADO → INICIANDO → PROCESSANDO → RESULTADO → CALLBACK
 *
 * Formato: 1 objecto JSON por linha (JSON Lines).
 *   {"t":"08:37:27.891","ref":"JOB_x","ev":"CRIADO","src":"ws"}
 *   {"t":"08:37:28.102","ref":"JOB_x","ev":"INICIANDO","sim":"1","mb":1024}
 *   {"t":"08:37:36.200","ref":"JOB_x","ev":"RESULTADO","status":"OK"}
 *
 * Características:
 *   - Async (Channel + coroutine) — não bloqueia o executor
 *   - Rotação diária (1 ficheiro/dia)
 *   - Retenção 30 dias
 *   - Cap por dia: 10 MB (aviso ao exceder, não bloqueia)
 *   - Fallback: se falhar escrita, loga em logcat e continua
 */
object AuditLog {

    private const val TAG = "SyrexAudit"
    private const val DIR_NAME = "audit"
    private const val RETENTION_DAYS = 30
    private const val MAX_FILE_MB = 10L
    private const val FLUSH_BATCH_MS = 500L

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile private var appDir: File? = null
    @Volatile private var initialized = false

    // Canal único — todas as chamadas event() enfileiram aqui.
    // Writer coroutine consome em lote a cada 500ms.
    private val channel = Channel<String>(capacity = 512, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val totalEscritos = AtomicLong(0)
    private val totalDescartados = AtomicLong(0)

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            try {
                val dir = File(context.filesDir, DIR_NAME)
                if (!dir.exists()) dir.mkdirs()
                appDir = dir
                initialized = true
                iniciarWriter()
                agendarLimpeza()
                Log.i(TAG, "init OK dir=${dir.absolutePath}")
            } catch (e: Exception) {
                Log.e(TAG, "init falhou: ${e.message}")
            }
        }
    }

    /**
     * Registar um evento. NUNCA bloqueia, NUNCA lança.
     *
     * @param ref  referência do pedido (JOB_xxx ou CONSULTA_xxx)
     * @param ev   tipo de evento (CRIADO, ENFILEIRADO, RESERVADO, INICIANDO,
     *             PROCESSANDO, RESULTADO, CALLBACK_OK, CALLBACK_RETRY,
     *             CALLBACK_ERRO, CANCELADO, INDETERMINADO, WATCHDOG)
     * @param extras mapa opcional de campos extra (serão adicionados ao JSON)
     */
    fun event(ref: String, ev: String, vararg extras: Pair<String, Any?>) {
        if (!initialized) return
        try {
            val ts = timeFmt.format(Date())
            val obj = JSONObject().apply {
                put("t", ts)
                put("ref", ref.take(80))
                put("ev", ev)
                for ((k, v) in extras) {
                    if (v != null) put(k, v)
                }
            }
            val line = obj.toString()
            val ok = channel.trySend(line).isSuccess
            if (!ok) {
                totalDescartados.incrementAndGet()
                if (totalDescartados.get() % 50L == 0L) {
                    Log.w(TAG, "canal cheio — ${totalDescartados.get()} eventos descartados")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "event erro: ${e.message}")
        }
    }

    /**
     * Força o flush do buffer para disco (usar em onDestroy do serviço).
     */
    suspend fun flushNow() {
        try {
            // Envia sentinela e espera drenar? Simples: pequeno delay.
            // O writer corre a cada 500ms; um delay de 600ms garante flush.
            kotlinx.coroutines.delay(FLUSH_BATCH_MS + 100L)
        } catch (_: Exception) {}
    }

    /**
     * Lista datas com ficheiro de audit (últimos 30 dias).
     */
    fun listDates(): List<String> {
        val dir = appDir ?: return emptyList()
        return try {
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".jsonl") }
                ?.map { it.name.removeSuffix(".jsonl") }
                ?.sortedDescending()
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Devolve o conteúdo de um dia (pode ser grande — usar com filtro).
     */
    fun readDate(date: String, maxLines: Int = 5000): List<String> {
        val dir = appDir ?: return emptyList()
        val f = File(dir, "$date.jsonl")
        if (!f.exists()) return emptyList()
        return try {
            f.useLines { seq ->
                seq.take(maxLines).toList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Lê entradas relacionadas com uma ref específica (últimos N dias).
     */
    fun readRef(ref: String, daysBack: Int = 3): List<String> {
        if (ref.isBlank()) return emptyList()
        val datas = listDates().take(daysBack)
        val result = mutableListOf<String>()
        for (d in datas) {
            val lines = readDate(d, 50000)
            for (l in lines) {
                if (l.contains("\"ref\":\"${ref}\"")) result.add(l)
            }
        }
        return result
    }

    fun stats(): String {
        return "escritos=${totalEscritos.get()} descartados=${totalDescartados.get()} ficheiros=${listDates().size}"
    }

    // ─────────────────────────────────────────────
    // INTERNO
    // ─────────────────────────────────────────────

    private fun iniciarWriter() {
        scope.launch {
            val buffer = mutableListOf<String>()
            var lastFlush = System.currentTimeMillis()

            while (true) {
                try {
                    // Espera por 1 item (com timeout de 500ms para flush periódico)
                    val first = kotlinx.coroutines.withTimeoutOrNull(FLUSH_BATCH_MS) {
                        channel.receive()
                    }
                    if (first != null) buffer.add(first)

                    // Drena sem bloquear
                    while (true) {
                        val mais = channel.tryReceive().getOrNull() ?: break
                        buffer.add(mais)
                        if (buffer.size >= 200) break
                    }

                    val now = System.currentTimeMillis()
                    if (buffer.isNotEmpty() && (now - lastFlush >= FLUSH_BATCH_MS || buffer.size >= 200)) {
                        escrever(buffer)
                        buffer.clear()
                        lastFlush = now
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "writer loop: ${e.message}")
                    try { kotlinx.coroutines.delay(2000L) } catch (_: Exception) {}
                }
            }
        }
    }

    private fun escrever(linhas: List<String>) {
        val dir = appDir ?: return
        if (linhas.isEmpty()) return
        try {
            val hoje = dateFmt.format(Date())
            val f = File(dir, "$hoje.jsonl")

            // Verificar tamanho
            if (f.exists() && f.length() > MAX_FILE_MB * 1024 * 1024) {
                // Não bloqueia escrita — apenas avisa 1x por sessão
                if (totalEscritos.get() % 1000L == 0L) {
                    Log.w(TAG, "ficheiro audit $hoje excedeu ${MAX_FILE_MB}MB")
                }
            }

            f.appendText(linhas.joinToString("\n", postfix = "\n"))
            totalEscritos.addAndGet(linhas.size.toLong())
        } catch (e: Exception) {
            Log.w(TAG, "escrever: ${e.message}")
        }
    }

    private fun agendarLimpeza() {
        scope.launch {
            try {
                kotlinx.coroutines.delay(60_000L)  // primeira limpeza após 1min
                while (true) {
                    limparAntigos()
                    kotlinx.coroutines.delay(24L * 60L * 60L * 1000L)  // depois a cada 24h
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                Log.w(TAG, "limpeza: ${e.message}")
            }
        }
    }

    private fun limparAntigos() {
        val dir = appDir ?: return
        try {
            val agora = System.currentTimeMillis()
            val limite = agora - RETENTION_DAYS * 24L * 60L * 60L * 1000L
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            dir.listFiles()?.forEach { f ->
                if (!f.isFile || !f.name.endsWith(".jsonl")) return@forEach
                val nome = f.name.removeSuffix(".jsonl")
                try {
                    val data = fmt.parse(nome) ?: return@forEach
                    if (data.time < limite) {
                        if (f.delete()) Log.i(TAG, "removido $nome (>${RETENTION_DAYS}d)")
                    }
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w(TAG, "limparAntigos: ${e.message}")
        }
    }
}
