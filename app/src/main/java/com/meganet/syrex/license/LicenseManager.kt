package com.meganet.syrex.license

import android.content.Context
import android.util.Log
import com.google.gson.JsonObject
import com.meganet.syrex.api.ApiClient
import com.meganet.syrex.model.Licenca
import com.meganet.syrex.settings.SyrexSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gestor de licenças do Syrex.
 *
 * Responsabilidades:
 *  - Validar código com o bot (`POST /api/licenca/validar`)
 *  - Guardar dados da licença nas prefs
 *  - Verificar estado (válida/expirada/sem)
 *  - Fornecer o estado à UI
 *
 * Regras de salto:
 *  - Device hardcoded `ADMIN_DEVICE_ID` → sempre OK
 *  - Modo Deus activo → sempre OK
 *
 * 🔒 v2.0 SEGURANÇA:
 *  - Nenhum log interpola `$lic` ou `$tokenCliente` — a data class `Licenca`
 *    tem `toString()` automático que inclui o token. Logs só com campos
 *    não sensíveis (clienteId, licencaAte, motivo).
 */
class LicenseManager(
    private val context: Context,
    private val settings: SyrexSettings
) {

    companion object {
        private const val TAG = "SyrexLic"
        /** Intervalo mínimo entre consultas automáticas ao servidor. */
        private const val INTERVALO_SYNC_MS = 5 * 60 * 1000L
    }

    // ============================================================
    // ESTADO
    // ============================================================

    fun estadoAtual(): Licenca {
        // Admin ou Modo Deus nunca precisam de licença
        if (settings.isAdminDevice()) {
            return Licenca(
                clienteId = if (settings.godModeAtivo) "GOD" else "ADMIN",
                token = settings.token,
                licencaAte = "9999-12-31",
                estado = Licenca.Estado.OK
            )
        }

        val estado = try {
            Licenca.Estado.valueOf(settings.licencaEstado)
        } catch (_: Exception) {
            Licenca.Estado.SEM_LICENCA
        }

        return Licenca(
            clienteId = settings.clienteId,
            // Token operacional (cliente ou global); a validade da licença não
            // depende dele — ver Licenca.temLicenca().
            token = settings.tokenEfetivo(),
            licencaAte = settings.licencaAte,
            estado = estado
        )
    }

    /**
     * Verifica se a licença está válida (só local, sem rede).
     * Admin e Modo Deus → sempre true.
     */
    fun temLicencaValida(): Boolean {
        if (settings.isAdminDevice()) return true
        if (settings.godModeAtivo) return true

        val lic = estadoAtual()
        if (!lic.temLicenca()) return false
        return !lic.estaExpirada() && lic.estado == Licenca.Estado.OK
    }

    fun estadoUI(): String {
        if (settings.godModeAtivo) return "GOD"
        if (settings.isAdminDevice()) return "ADMIN"

        val lic = estadoAtual()
        return when {
            lic.estado == Licenca.Estado.SEM_LICENCA -> "SEM_LICENCA"
            lic.estado == Licenca.Estado.EXPIRADA || lic.estaExpirada() -> "EXPIRADA"
            lic.estado == Licenca.Estado.INVALIDA -> "INVALIDA"
            lic.estado == Licenca.Estado.BLOQUEADA -> "BLOQUEADA"
            lic.diasRestantes() <= 3 -> "EXPIRA_BREVE"
            else -> "OK"
        }
    }

    // ============================================================
    // VALIDAÇÃO COM O BOT
    // ============================================================

    suspend fun validarCodigo(codigo: String): Result<Licenca> {
        val codigoLimpo = codigo.trim().uppercase()
        if (codigoLimpo.isEmpty()) {
            return Result.failure(Exception("FORMATO_INVALIDO"))
        }

        val url = settings.botUrl
        if (url.isEmpty()) {
            return Result.failure(Exception("SEM_URL_BOT"))
        }

        val body = JsonObject().apply {
            addProperty("codigo", codigoLimpo)
            addProperty("device_id", settings.deviceId)
        }

        Log.i(TAG, "A validar código: $codigoLimpo (device=${settings.deviceId})")

        return try {
            val resp = withContext(Dispatchers.IO) {
                ApiClient.get(url).validarLicenca(body)
            }

            if (!resp.isSuccessful) {
                Log.w(TAG, "HTTP ${resp.code()}")
                return Result.failure(Exception("HTTP_${resp.code()}"))
            }

            val json = resp.body() ?: return Result.failure(Exception("RESPOSTA_VAZIA"))
            val ok = json.get("ok")?.asBoolean ?: false

            if (!ok) {
                val motivo = json.get("erro")?.asString ?: "ERRO_DESCONHECIDO"
                Log.w(TAG, "Validação rejeitada: $motivo")
                gravarEstadoErro(motivo)
                return Result.failure(Exception(motivo))
            }

            val clienteId = json.get("cliente_id")?.asString ?: ""
            val tokenCliente = json.get("token")?.asString ?: ""
            val licencaAte = json.get("licenca_ate")?.asString ?: ""

            if (tokenCliente.isBlank()) {
                return Result.failure(Exception("TOKEN_VAZIO"))
            }

            settings.clienteId = clienteId
            settings.clienteToken = tokenCliente
            settings.licencaAte = licencaAte
            settings.licencaEstado = Licenca.Estado.OK.name
            settings.licencaUltimaValidacao = System.currentTimeMillis()

            val lic = Licenca(clienteId, tokenCliente, licencaAte, Licenca.Estado.OK)
            // v2.0: NÃO logar $lic — Licenca é data class e o toString()
            // inclui o token. Logar só campos não sensíveis.
            Log.i(TAG, "Licença OK: cliente=$clienteId ate=$licencaAte")
            Result.success(lic)

        } catch (e: Exception) {
            Log.e(TAG, "Erro ao validar: ${e.message}")
            Result.failure(e)
        }
    }

    // ============================================================
    // SINCRONIZAÇÃO COM O SYNTRA (device + tenant)
    // ============================================================

    private val syncLock = Any()

    @Volatile
    private var ultimaSyncEm = 0L

    /**
     * Primeiro acesso: liga o aparelho à conta SYNTRA (tenantId) e lê a licença.
     * A conta fica gravada mesmo se a rede falhar, para o retry ser automático.
     */
    suspend fun vincularTenant(tenantId: String): Result<Licenca> {
        val tid = tenantId.trim()
        if (tid.isEmpty()) return Result.failure(Exception("TENANT_VAZIO"))
        if (!Regex("^[A-Za-z0-9_-]{1,80}$").matches(tid)) {
            return Result.failure(Exception("TENANT_INVALIDO"))
        }
        settings.tenantId = tid
        return sincronizarEstado(forcar = true)
    }

    /**
     * Consulta o estado real da licença no servidor.
     * Falhas (rede, timeout, HTTP) NUNCA alteram o estado local.
     */
    suspend fun sincronizarEstado(forcar: Boolean = false): Result<Licenca> {
        if (settings.isAdminDevice()) return Result.success(estadoAtual())
        if (settings.godModeAtivo) return Result.success(estadoAtual())

        val tenantId = settings.tenantId.trim()
        if (tenantId.isEmpty()) return Result.failure(Exception("SEM_TENANT"))

        val url = settings.botUrl
        if (url.isEmpty()) return Result.failure(Exception("SEM_URL_BOT"))

        val agora = System.currentTimeMillis()
        synchronized(syncLock) {
            if (!forcar && agora - ultimaSyncEm < INTERVALO_SYNC_MS) {
                return Result.success(estadoAtual())
            }
        }

        return try {
            val resp = withContext(Dispatchers.IO) {
                val auth = settings.tokenEfetivo().takeIf { url.startsWith("https://") && it.isNotBlank() }
                ApiClient.get(url).licencaStatus(settings.deviceId, tenantId, auth?.let { "Bearer $it" })
            }
            if (!resp.isSuccessful) {
                Log.w(TAG, "Status licença HTTP ${resp.code()} (sem alterações)")
                return Result.failure(Exception("HTTP_${resp.code()}"))
            }
            val json = resp.body() ?: return Result.failure(Exception("RESPOSTA_VAZIA"))
            if (json.get("ok")?.asBoolean != true) {
                val motivo = json.get("error")?.asString ?: "ERRO_SERVIDOR"
                Log.w(TAG, "Status licença recusado: $motivo (sem alterações)")
                return Result.failure(Exception(motivo))
            }
            // Só marca a sincronização como feita quando a resposta foi aceite;
            // caso contrário uma falha de rede bloqueava as tentativas seguintes 5 min.
            synchronized(syncLock) { ultimaSyncEm = System.currentTimeMillis() }
            Result.success(aplicarEstado(json))
        } catch (e: Exception) {
            Log.w(TAG, "Status licença falhou: ${e.message} (sem alterações)")
            Result.failure(e)
        }
    }

    /** Aplica a licença que veio na resposta do heartbeat (sem pedido extra). */
    fun aplicarEstadoServidor(json: JsonObject): Licenca? {
        return try {
            if (json.get("ok")?.asBoolean != true) return null
            aplicarEstado(json)
        } catch (_: Exception) {
            null
        }
    }

    private fun aplicarEstado(json: JsonObject): Licenca {
        val active = json.get("active")?.asBoolean ?: false
        val clienteId = json.get("clienteId")?.asString ?: ""
        val ate = json.get("licenca_ate")?.asString ?: ""

        settings.licencaServidorInativa = !active
        // Motivo reportado pelo servidor (ex.: LICENCA_SUSPENSA) — só informativo.
        settings.licencaMotivoServidor = json.get("motivo")?.asString ?: ""
        if (clienteId.isNotBlank()) settings.clienteId = clienteId
        if (ate.isNotBlank()) settings.licencaAte = ate
        settings.licencaEstado = if (active) Licenca.Estado.OK.name else Licenca.Estado.EXPIRADA.name
        settings.licencaUltimaValidacao = System.currentTimeMillis()

        Log.i(
            TAG,
            "Licença SYNTRA: active=$active cliente=${clienteId.ifBlank { "-" }} " +
                "ate=${ate.ifBlank { "-" }}"
        )
        return Licenca(
            clienteId = clienteId,
            token = settings.tokenEfetivo(),
            licencaAte = ate,
            estado = if (active) Licenca.Estado.OK else Licenca.Estado.EXPIRADA
        )
    }

    /**
     * Motivo de bloqueio, ou null quando pode operar.
     *
     * Só bloqueia em dois casos:
     *  1) o servidor confirmou explicitamente `active: false`;
     *  2) a data local (licenca_ate) já passou — não renovou a tempo.
     *
     * Falha de rede, timeout, servidor em baixo ou sem tenant configurado
     * devolvem null: nunca bloqueiam.
     */
    fun motivoBloqueio(): String? {
        if (settings.isAdminDevice()) return null
        if (settings.godModeAtivo) return null
        if (settings.licencaServidorInativa) return "LICENCA_INATIVA"

        val lic = estadoAtual()
        if (lic.licencaAte.isNotBlank() && lic.estaExpirada()) return "LICENCA_EXPIRADA"
        return null
    }

    // ============================================================
    // HELPERS INTERNOS
    // ============================================================

    private fun gravarEstadoErro(motivo: String) {
        val estado = when (motivo) {
            "LICENCA_EXPIRADA" -> Licenca.Estado.EXPIRADA
            "CLIENTE_BLOQUEADO" -> Licenca.Estado.BLOQUEADA
            "TOKEN_INVALIDO" -> Licenca.Estado.INVALIDA
            "CODIGO_INVALIDO" -> Licenca.Estado.INVALIDA
            "FORMATO_INVALIDO" -> Licenca.Estado.INVALIDA
            else -> Licenca.Estado.INVALIDA
        }
        settings.licencaEstado = estado.name
    }

    // ============================================================
    // UTILITÁRIOS
    // ============================================================

    fun verificarExpiracao() {
        if (settings.isAdminDevice()) return
        if (settings.godModeAtivo) return

        val lic = estadoAtual()
        if (lic.licencaAte.isBlank()) return

        if (lic.estaExpirada()) {
            settings.licencaEstado = Licenca.Estado.EXPIRADA.name
            Log.i(TAG, "Licença expirou após 23:59:59 de ${lic.licencaAte}")
        }
    }

    fun precisaDeActivar(): Boolean {
        if (settings.isAdminDevice()) return false
        if (settings.godModeAtivo) return false
        verificarExpiracao()
        return !temLicencaValida()
    }

    fun resumoUI(): String {
        if (settings.godModeAtivo) return "🔑 Modo Deus activo"
        if (settings.isAdminDevice()) return "Admin (sem licença necessária)"

        val lic = estadoAtual()
        return when (lic.estado) {
            Licenca.Estado.SEM_LICENCA -> "Sem licença"
            Licenca.Estado.INVALIDA -> "Código inválido"
            Licenca.Estado.BLOQUEADA -> "Bloqueada pelo fornecedor"
            Licenca.Estado.EXPIRADA -> "Expirada em ${lic.licencaAte}"
            Licenca.Estado.OK -> {
                val dias = lic.diasRestantes()
                when {
                    dias <= 0 -> "Expira hoje"
                    dias == 1 -> "Expira amanhã"
                    else -> "$dias dias restantes"
                }
            }
        }
    }
}
