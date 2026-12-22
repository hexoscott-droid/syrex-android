package com.meganet.syrex.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.meganet.syrex.util.GodCode

class SyrexSettings(context: Context) {

    companion object {
        const val DOMINIO_OFICIAL = "https://skybyte-syrex.duckdns.org"
        private const val PREFS_APP = "syrex_prefs"
        private const val PREFS_SETTINGS = "syrex_settings"

        const val ENTREGA_AUTO = "auto"
        const val ENTREGA_WS = "ws"
        const val ENTREGA_POLL = "poll"
    }

    private val appPrefs: SharedPreferences =
        context.getSharedPreferences(PREFS_APP, Context.MODE_PRIVATE)
    private val settingsPrefs: SharedPreferences =
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)

    // ============================================================
    // IDENTIDADE DO DEVICE
    // ============================================================
    var deviceId: String
        get() = appPrefs.getString("device_id", "") ?: ""
        set(v) = appPrefs.edit().putString("device_id", v).apply()

    var androidId: String
        get() = appPrefs.getString("android_id", "") ?: ""
        set(v) = appPrefs.edit().putString("android_id", v).apply()

    // ============================================================
    // SERVIDOR
    // ============================================================
    // A capacidade negociada com um bot não se aplica a outro servidor.
    var devolverPedido: Boolean
        get() = botUrl.isNotBlank() && settingsPrefs.getString("devolver_pedido_url", null) == botUrl
        set(valor) {
            settingsPrefs.edit().putString("devolver_pedido_url", if (valor) botUrl else null).apply()
        }

    var botUrl: String
        get() = settingsPrefs.getString("bot_url", DOMINIO_OFICIAL) ?: DOMINIO_OFICIAL
        set(v) = settingsPrefs.edit().putString("bot_url", v).apply()

    // Publicar domínio e credencial juntos, sem reutilizar tokens entre servidores.
    fun guardarLigacao(url: String, novo: String, mudou: Boolean) {
        val editor = settingsPrefs.edit().putString("bot_url", url)
        if (novo.isNotBlank()) {
            if (mudou || isAdminDevice() || clienteToken.isBlank()) {
                editor.putString("token", novo)
                if (mudou) editor.remove("cliente_token")
            } else {
                editor.putString("cliente_token", novo)
            }
        }
        editor.apply()
    }

    var token: String
        get() = settingsPrefs.getString("token", "Shanila") ?: "Shanila"
        set(v) = settingsPrefs.edit().putString("token", v).apply()

    // ============================================================
    // ENTREGA (WS / POLL)
    // ============================================================
    var modoEntrega: String
        get() {
            val v = settingsPrefs.getString("modo_entrega", ENTREGA_AUTO) ?: ENTREGA_AUTO
            return when (v.lowercase()) {
                ENTREGA_WS, ENTREGA_POLL, ENTREGA_AUTO -> v.lowercase()
                else -> ENTREGA_AUTO
            }
        }
        set(v) {
            val n = when (v.lowercase()) {
                ENTREGA_WS, ENTREGA_POLL, ENTREGA_AUTO -> v.lowercase()
                else -> ENTREGA_AUTO
            }
            settingsPrefs.edit().putString("modo_entrega", n).apply()
        }

    fun usaWebSocket(): Boolean = modoEntrega == ENTREGA_AUTO || modoEntrega == ENTREGA_WS
    fun usaPoll(): Boolean = modoEntrega == ENTREGA_AUTO || modoEntrega == ENTREGA_POLL

    // ============================================================
    // PAUSA OPERACIONAL
    // ============================================================
    var pausaOperacional: Boolean
        get() = appPrefs.getBoolean("pausa_operacional", false)
        set(v) = appPrefs.edit().putBoolean("pausa_operacional", v).apply()

    var pausaOperacionalMotivo: String
        get() = appPrefs.getString("pausa_operacional_motivo", "") ?: ""
        set(v) = appPrefs.edit().putString("pausa_operacional_motivo", v).apply()

    var pausaOperacionalDesde: Long
        get() = appPrefs.getLong("pausa_operacional_desde", 0L)
        set(v) = appPrefs.edit().putLong("pausa_operacional_desde", v).apply()

    fun activarPausaOperacional(motivo: String) {
        pausaOperacional = true
        pausaOperacionalMotivo = motivo
        pausaOperacionalDesde = System.currentTimeMillis()
    }

    fun limparPausaOperacional() {
        pausaOperacional = false
        pausaOperacionalMotivo = ""
        pausaOperacionalDesde = 0L
    }

    // ============================================================
    // LICENÇA (cliente)
    // ============================================================
    var clienteId: String
        get() = settingsPrefs.getString("cliente_id", "") ?: ""
        set(v) = settingsPrefs.edit().putString("cliente_id", v).apply()

    var clienteToken: String
        get() = settingsPrefs.getString("cliente_token", "") ?: ""
        set(v) = settingsPrefs.edit().putString("cliente_token", v).apply()

    var licencaAte: String
        get() = settingsPrefs.getString("licenca_ate", "") ?: ""
        set(v) = settingsPrefs.edit().putString("licenca_ate", v).apply()

    var licencaEstado: String
        get() = settingsPrefs.getString("licenca_estado", "SEM_LICENCA") ?: "SEM_LICENCA"
        set(v) = settingsPrefs.edit().putString("licenca_estado", v).apply()

    var licencaUltimaValidacao: Long
        get() = settingsPrefs.getLong("licenca_ultima_validacao", 0L)
        set(v) = settingsPrefs.edit().putLong("licenca_ultima_validacao", v).apply()

    /** Conta SYNTRA (tenant) a que este aparelho está ligado. */
    var tenantId: String
        get() = settingsPrefs.getString("tenant_id", "") ?: ""
        set(v) = settingsPrefs.edit().putString("tenant_id", v.trim()).apply()

    /**
     * true apenas quando o SERVIDOR confirmou `active: false`.
     * Nunca é ligado por falha de rede, timeout ou erro do servidor.
     */
    var licencaServidorInativa: Boolean
        get() = settingsPrefs.getBoolean("licenca_servidor_inativa", false)
        set(v) = settingsPrefs.edit().putBoolean("licenca_servidor_inativa", v).apply()

    /** Último motivo devolvido pelo servidor (LICENCA_SUSPENSA, LICENCA_EXPIRADA, ...). */
    var licencaMotivoServidor: String
        get() = settingsPrefs.getString("licenca_motivo_servidor", "") ?: ""
        set(v) = settingsPrefs.edit().putString("licenca_motivo_servidor", v).apply()

    // ============================================================
    // VÍNCULO
    // ============================================================
    var vinculoAtivo: Boolean
        get() = appPrefs.getBoolean("vinculo_ativo", false)
        set(v) = appPrefs.edit().putBoolean("vinculo_ativo", v).apply()

    var vinculoTipo: String
        get() = appPrefs.getString("vinculo_tipo", "") ?: ""
        set(v) = appPrefs.edit().putString("vinculo_tipo", v).apply()

    var vinculoAlvo: String
        get() = appPrefs.getString("vinculo_alvo", "") ?: ""
        set(v) = appPrefs.edit().putString("vinculo_alvo", v).apply()

    var vinculoLigadoEm: String
        get() = appPrefs.getString("vinculo_ligado_em", "") ?: ""
        set(v) = appPrefs.edit().putString("vinculo_ligado_em", v).apply()

    var vinculoUltimaConsulta: Long
        get() = appPrefs.getLong("vinculo_ultima_consulta", 0L)
        set(v) = appPrefs.edit().putLong("vinculo_ultima_consulta", v).apply()

    fun actualizarVinculo(ativo: Boolean, tipo: String?, alvo: String?, ligadoEm: String?) {
        vinculoAtivo = ativo
        vinculoTipo = tipo ?: ""
        vinculoAlvo = alvo ?: ""
        vinculoLigadoEm = ligadoEm ?: ""
        vinculoUltimaConsulta = System.currentTimeMillis()
    }

    fun limparVinculo() {
        vinculoAtivo = false
        vinculoTipo = ""
        vinculoAlvo = ""
        vinculoLigadoEm = ""
        vinculoUltimaConsulta = System.currentTimeMillis()
    }

    fun vinculoResumo(): String {
        if (!vinculoAtivo) return "Sem vínculo"
        val t = when (vinculoTipo) {
            "fila" -> "Fila"
            "grupo" -> "Grupo"
            else -> vinculoTipo
        }
        return "$t: ${vinculoAlvo.ifBlank { "-" }}"
    }

    // ============================================================
    // MODO DEUS (GodMode)
    // ============================================================
    var godModeAtivo: Boolean
        get() = settingsPrefs.getBoolean("god_mode_ativo", false)
        set(v) = settingsPrefs.edit().putBoolean("god_mode_ativo", v).apply()

    var godModeAtivadoEm: Long
        get() = settingsPrefs.getLong("god_mode_ativado_em", 0L)
        set(v) = settingsPrefs.edit().putLong("god_mode_ativado_em", v).apply()

    var godModeProva: String
        get() = settingsPrefs.getString("god_mode_prova", "") ?: ""
        set(v) = settingsPrefs.edit().putString("god_mode_prova", v).apply()

    var godModeTentativas: Int
        get() = settingsPrefs.getInt("god_mode_tentativas", 0)
        set(v) = settingsPrefs.edit().putInt("god_mode_tentativas", v).apply()

    var godModeUltimaTentativa: Long
        get() = settingsPrefs.getLong("god_mode_ultima_tentativa", 0L)
        set(v) = settingsPrefs.edit().putLong("god_mode_ultima_tentativa", v).apply()

    var godModeBloqueadoAte: Long
        get() = settingsPrefs.getLong("god_mode_bloqueado_ate", 0L)
        set(v) = settingsPrefs.edit().putLong("god_mode_bloqueado_ate", v).apply()

    // ============================================================
    // LEITURA DE ECRÃ (USSD) — DIÁRIO
    // ============================================================
    var ussdRetries: Int
        get() = settingsPrefs.getInt("ussd_retries", 2)
        set(v) = settingsPrefs.edit().putInt("ussd_retries", v).apply()

    var ussdTimeoutSeg: Int
        get() = settingsPrefs.getInt("ussd_timeout_seg", 5)
        set(v) = settingsPrefs.edit().putInt("ussd_timeout_seg", v).apply()

    var ussdTexto1: String
        get() = settingsPrefs.getString("ussd_texto_1", "Transferir Megas") ?: "Transferir Megas"
        set(v) = settingsPrefs.edit().putString("ussd_texto_1", v).apply()

    var ussdTexto2: String
        get() = settingsPrefs.getString("ussd_texto_2", "Megabytes") ?: "Megabytes"
        set(v) = settingsPrefs.edit().putString("ussd_texto_2", v).apply()

    var ussdTexto3: String
        get() = settingsPrefs.getString("ussd_texto_3", "Quantos megas") ?: "Quantos megas"
        set(v) = settingsPrefs.edit().putString("ussd_texto_3", v).apply()

    var ussdTexto4: String
        get() = settingsPrefs.getString("ussd_texto_4", "numero do recipiente") ?: "numero do recipiente"
        set(v) = settingsPrefs.edit().putString("ussd_texto_4", v).apply()

    var ussdTexto5: String
        get() = settingsPrefs.getString("ussd_texto_5", "Enviar") ?: "Enviar"
        set(v) = settingsPrefs.edit().putString("ussd_texto_5", v).apply()

    // ============================================================
    // FLUXO SEMANAL
    // ============================================================
    var ussdSemanalOpcaoPagamento: String
        get() = settingsPrefs.getString("ussd_sem_pgto", "2") ?: "2"
        set(v) = settingsPrefs.edit().putString("ussd_sem_pgto", v).apply()

    var ussdSemanalOpcaoAtivarOutro: String
        get() = settingsPrefs.getString("ussd_sem_ativ", "2") ?: "2"
        set(v) = settingsPrefs.edit().putString("ussd_sem_ativ", v).apply()

    var ussdSemanalOpcaoConfirmar: String
        get() = settingsPrefs.getString("ussd_sem_conf", "1") ?: "1"
        set(v) = settingsPrefs.edit().putString("ussd_sem_conf", v).apply()

    var ussdSemanalTextosPagamento: String
        get() = settingsPrefs.getString("ussd_sem_txt_pgto", "M-Pesa|Credito|Crédito|Txuna|Pagamento") ?: "M-Pesa|Credito|Crédito|Txuna|Pagamento"
        set(v) = settingsPrefs.edit().putString("ussd_sem_txt_pgto", v).apply()

    var ussdSemanalTextosAtivacao: String
        get() = settingsPrefs.getString("ussd_sem_txt_ativ", "meu numero|meu número|outro numero|outro número|Activar|Ativar") ?: "meu numero|meu número|outro numero|outro número|Activar|Ativar"
        set(v) = settingsPrefs.edit().putString("ussd_sem_txt_ativ", v).apply()

    // ============================================================
    // HELPERS DE AUTORIZAÇÃO
    // ============================================================
    fun tokenEfetivo(): String {
        if (isAdminDevice()) return token
        return clienteToken.ifBlank { token }
    }

    fun isAdminDevice(): Boolean {
        if (!godModeAtivo) return false
        
        val provaValida = GodCode.verificarProva(deviceId, godModeAtivadoEm, godModeProva)
        
        if (!provaValida) {
            godModeAtivo = false
            godModeProva = ""
            Log.w("SyrexSettings", "Tentativa de bypass do GodMode detetada.")
            return false
        }
        return true
    }

    // ============================================================
    // LIMITES
    // ============================================================
    var limiteSim1: Int
        get() = settingsPrefs.getInt("limite_sim1", 10)
        set(v) { settingsPrefs.edit().putInt("limite_sim1", v).apply(); try { com.meganet.syrex.util.CacheSync.notificar() } catch (_: Exception) {} }

    var limiteSim2: Int
        get() = settingsPrefs.getInt("limite_sim2", 10)
        set(v) { settingsPrefs.edit().putInt("limite_sim2", v).apply(); try { com.meganet.syrex.util.CacheSync.notificar() } catch (_: Exception) {} }

    // ============================================================
    // POLL
    // ============================================================
    var pollIntervaloSeg: Int
        get() = settingsPrefs.getInt("poll_intervalo", 15)
        set(v) = settingsPrefs.edit().putInt("poll_intervalo", v).apply()

    // ============================================================
    // ALERTAS / NOTIFICAÇÕES
    // ============================================================
    var alertasAtivos: Boolean
        get() = settingsPrefs.getBoolean("alertas_ativos", true)
        set(v) = settingsPrefs.edit().putBoolean("alertas_ativos", v).apply()

    // ============================================================
    // VOZ
    // ============================================================
    var vozAtiva: Boolean
        get() = settingsPrefs.getBoolean("voz_ativa", true)
        set(v) = settingsPrefs.edit().putBoolean("voz_ativa", v).apply()

    // ─── v2.0: Keep Awake ───
    /** Se true, mantém o CPU + Wifi acordados com o motor ligado */
    // Retry configurável do pedido (ERRO / INDETERMINADO)
    var appMaxRetries: Int
        get() = settingsPrefs.getInt("app_max_retries", 2)
        set(v) = settingsPrefs.edit().putInt("app_max_retries", v.coerceIn(1, 10)).apply()

    // Se o mesmo motivo de erro se repetir 2x, desiste imediatamente
    var pararNoMesmoErro: Boolean
        get() = settingsPrefs.getBoolean("parar_no_mesmo_erro", true)
        set(v) = settingsPrefs.edit().putBoolean("parar_no_mesmo_erro", v).apply()

    var keepAwakeAtivo: Boolean
        get() = settingsPrefs.getBoolean("keep_awake_ativo", true)  // default true: mantém ecrã ligado
        set(v) = settingsPrefs.edit().putBoolean("keep_awake_ativo", v).apply()

    /** Se true, WakeLock só é adquirido quando o telemóvel está a carregar */
    var keepAwakeSoComCorrente: Boolean
        get() = settingsPrefs.getBoolean("keep_awake_so_corrente", false)  // default false: funciona sem carregador
        set(v) = settingsPrefs.edit().putBoolean("keep_awake_so_corrente", v).apply()

    var vozIdioma: String
        get() = settingsPrefs.getString("voz_idioma", "pt-PT") ?: "pt-PT"
        set(v) = settingsPrefs.edit().putString("voz_idioma", v).apply()

    var vozVelocidade: Float
        get() = settingsPrefs.getFloat("voz_velocidade", 1.2f)
        set(v) = settingsPrefs.edit().putFloat("voz_velocidade", v).apply()

    // ============================================================
    // SCREEN LOCK (Fase 3)
    // ============================================================
    var screenLockPinHash: String
        get() = appPrefs.getString("screen_lock_pin_hash", "") ?: ""
        private set(value) { appPrefs.edit().putString("screen_lock_pin_hash", value).apply() }

    fun temPinLock(): Boolean = screenLockPinHash.isNotBlank()

    fun definirPinLock(pin: String) {
        require(pin.length in 4..8 && pin.all { it.isDigit() }) {
            "PIN deve ter 4-8 digitos"
        }
        screenLockPinHash = hashPin(pin)
    }

    fun verificarPinLock(pin: String): Boolean {
        if (screenLockPinHash.isBlank()) return false
        if (pin.length < 4 || !pin.all { it.isDigit() }) return false
        return hashPin(pin) == screenLockPinHash
    }

    private fun hashPin(pin: String): String {
        val salt = deviceId.ifBlank { "syrex" }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        return digest.digest("$salt:$pin".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    // ============================================================
    // SEGURANÇA
    // ============================================================
    var pinReset: String
        get() = settingsPrefs.getString("pin_reset", "0000") ?: "0000"
        set(v) = settingsPrefs.edit().putString("pin_reset", v).apply()

    // ============================================================
    // MOTOR
    // ============================================================
    var motorOn: Boolean
        get() = appPrefs.getBoolean("motor_on", false)
        set(v) = appPrefs.edit().putBoolean("motor_on", v).apply()

    var motorDesde: Long
        get() = appPrefs.getLong("motor_since", 0L)
        set(v) = appPrefs.edit().putLong("motor_since", v).apply()

    // ============================================================
    // CONTADORES
    // ============================================================
    var countSim1: Int
        get() = appPrefs.getInt("count_sim1", 0)
        set(v) { appPrefs.edit().putInt("count_sim1", v).apply(); try { com.meganet.syrex.util.CacheSync.notificar() } catch (_: Exception) {} }

    var countSim2: Int
        get() = appPrefs.getInt("count_sim2", 0)
        set(v) { appPrefs.edit().putInt("count_sim2", v).apply(); try { com.meganet.syrex.util.CacheSync.notificar() } catch (_: Exception) {} }

    var contadoresDia: String
        get() = appPrefs.getString("contadores_dia", "") ?: ""
        set(v) = appPrefs.edit().putString("contadores_dia", v).apply()

    // ============================================================
    // ESTATÍSTICAS
    // ============================================================
    var statsDia: String
        get() = appPrefs.getString("stats_dia", "") ?: ""
        set(v) = appPrefs.edit().putString("stats_dia", v).apply()

    var statsTotalMb: Int
        get() = appPrefs.getInt("stats_total_mb", 0)
        set(v) = appPrefs.edit().putInt("stats_total_mb", v).apply()

    var statsPedidos: Int
        get() = appPrefs.getInt("stats_pedidos", 0)
        set(v) = appPrefs.edit().putInt("stats_pedidos", v).apply()

    var statsOk: Int
        get() = appPrefs.getInt("stats_ok", 0)
        set(v) = appPrefs.edit().putInt("stats_ok", v).apply()

    var statsFalhas: Int
        get() = appPrefs.getInt("stats_falhas", 0)
        set(v) = appPrefs.edit().putInt("stats_falhas", v).apply()

    // ============================================================
    // MARCOS
    // ============================================================
    var marco50Disparado: Boolean
        get() = appPrefs.getBoolean("marco_50_disparado", false)
        set(v) = appPrefs.edit().putBoolean("marco_50_disparado", v).apply()

    // ============================================================
    // SALDO MANUAL
    // ============================================================
    var sim1Manual: Boolean
        get() = appPrefs.getBoolean("sim1_manual", false)
        set(v) = appPrefs.edit().putBoolean("sim1_manual", v).apply()

    var sim2Manual: Boolean
        get() = appPrefs.getBoolean("sim2_manual", false)
        set(v) = appPrefs.edit().putBoolean("sim2_manual", v).apply()

    // ============================================================
    // AGENDAMENTO HORÁRIO
    // ============================================================
    var agendamentoAtivo: Boolean
        get() = settingsPrefs.getBoolean("agendamento_ativo", false)
        set(v) = settingsPrefs.edit().putBoolean("agendamento_ativo", v).apply()

    var horaLigar: String
        get() = settingsPrefs.getString("hora_ligar", "06:30") ?: "06:30"
        set(v) = settingsPrefs.edit().putString("hora_ligar", v).apply()

    var horaDesligar: String
        get() = settingsPrefs.getString("hora_desligar", "22:00") ?: "22:00"
        set(v) = settingsPrefs.edit().putString("hora_desligar", v).apply()

    // ============================================================
    // ESTADO DO SERVIÇO
    // ============================================================
    var servicoACorrer: Boolean
        get() = appPrefs.getBoolean("servico_a_correr", false)
        set(v) = appPrefs.edit().putBoolean("servico_a_correr", v).apply()

    var servicoPausado: Boolean
        get() = appPrefs.getBoolean("servico_pausado", false)
        set(v) = appPrefs.edit().putBoolean("servico_pausado", v).apply()

    var ultimoServicoInicio: Long
        get() = appPrefs.getLong("ultimo_servico_inicio", 0L)
        set(v) = appPrefs.edit().putLong("ultimo_servico_inicio", v).apply()

    // ============================================================
    // HELPERS — RESET DIÁRIO
    // ============================================================

    fun resetDiarioSeNecessario(): Boolean {
        val hoje = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
        var mudou = false

        if (statsDia != hoje) {
            statsDia = hoje
            statsTotalMb = 0
            statsPedidos = 0
            statsOk = 0
            statsFalhas = 0
            marco50Disparado = false
            mudou = true
        }

        val mudouContadores = resetContadoresDiarioSeNecessario()
        if (mudouContadores) mudou = true

        return mudou
    }

    fun resetContadoresDiarioSeNecessario(): Boolean {
        val hoje = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
        val ultimo = contadoresDia

        if (ultimo.isBlank()) {
            contadoresDia = hoje
            return false
        }
        if (ultimo == hoje) return false

        countSim1 = 0
        countSim2 = 0
        contadoresDia = hoje
        return true
    }

    fun resetContadores() {
        countSim1 = 0
        countSim2 = 0
        val hoje = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date())
        contadoresDia = hoje
    }

    /** Reseta só o contador do SIM indicado, sem mexer no outro SIM nem no reset diário. */
    fun resetContadorSim(sim: String) {
        when (sim) {
            "1" -> countSim1 = 0
            "2" -> countSim2 = 0
        }
    }

    fun limparTudo() {
        appPrefs.edit().clear().apply()
        settingsPrefs.edit().clear().apply()
    }

    fun limparLicenca() {
        clienteId = ""
        clienteToken = ""
        licencaAte = ""
        licencaEstado = "SEM_LICENCA"
        licencaUltimaValidacao = 0L
        tenantId = ""
        licencaServidorInativa = false
        licencaMotivoServidor = ""
    }
}
