package com.meganet.syrex.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.meganet.syrex.settings.SyrexSettings
import java.util.ArrayDeque
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Motor de voz do Syrex.
 *
 * Regras (Bloco E):
 *  - 7 eventos falam (ver VoiceEvent)
 *  - Prioridade: CRITICA interrompe, ALTA espera
 *  - Silencia durante USSD (fila mantém críticas)
 *  - Espera outras apps (excepto críticas)
 *  - Textos personalizáveis nas Definições
 *  - Idioma e velocidade configuráveis
 *
 * SINGLETON:
 *  - Uma só instância partilhada entre MainActivity, SettingsActivity e ExecutorService
 *  - Evita falar duas vezes ao mesmo tempo
 *  - Criar via TtsManager.get(context, settings)
 */
class TtsManager private constructor(
    context: Context,
    private val settings: SyrexSettings
) {

    companion object {
        private const val TAG = "SyrexTTS"

        @Volatile
        private var instance: TtsManager? = null

        /**
         * Devolve a instância singleton do TtsManager.
         * Cria na primeira chamada; devolve a mesma nas seguintes.
         */
        fun get(context: Context, settings: SyrexSettings): TtsManager {
            return instance ?: synchronized(this) {
                instance ?: TtsManager(context.applicationContext, settings).also {
                    instance = it
                    Log.i(TAG, "Singleton criado")
                }
            }
        }

        /**
         * Liberta a instância (usado em testes ou quando se quer forçar recreação).
         */
        fun release() {
            instance?.shutdown()
            instance = null
        }
    }

    // ------------------------------------------------------------
    // ESTADO
    // ------------------------------------------------------------

    private val lock = Any()

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var pronto = false

    /** Fila de eventos ALTA à espera de vez. Críticas NÃO entram na fila. */
    private val fila = ArrayDeque<Mensagem>()

    /** Se estamos a falar agora */
    private var aFalar = false

    /** Se estamos dentro de um USSD — bloqueia toda a voz, menos críticas em espera */
    private var ussdActivo = false

    /** Fila de críticas que ficaram presas durante USSD */
    private val criticasPendentes = ArrayDeque<Mensagem>()

    private data class Mensagem(
        val evento: VoiceEvent,
        val texto: String,
        val concluida: CompletableDeferred<Unit>? = null,
        // 3.6 · hora de chegada: um aviso velho não vale a pena ser dito
        val criadoEm: Long = System.currentTimeMillis()
    )

    /** Conclusões associadas aos utterances, para aguardar o aviso antes do USSD. */
    private val conclusoes = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    // ------------------------------------------------------------
    // INICIALIZAÇÃO
    // ------------------------------------------------------------

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                pronto = true
                aplicarConfiguracoes()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        synchronized(lock) { aFalar = true }
                    }

                    override fun onDone(utteranceId: String?) {
                        concluirUtterance(utteranceId)
                        synchronized(lock) {
                            aFalar = false
                            proximaLocked()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        concluirUtterance(utteranceId)
                        synchronized(lock) {
                            aFalar = false
                            proximaLocked()
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        concluirUtterance(utteranceId)
                        synchronized(lock) {
                            aFalar = false
                            proximaLocked()
                        }
                    }
                })
                Log.i(TAG, "TTS pronto")
            } else {
                pronto = false
                Log.w(TAG, "TTS falhou a inicializar (status=$status)")
            }
        }
    }

    // ------------------------------------------------------------
    // CONFIGURAÇÕES
    // ------------------------------------------------------------

    private fun aplicarConfiguracoes() {
        val idioma = try {
            Locale.forLanguageTag(settings.vozIdioma)
        } catch (_: Exception) {
            Locale("pt", "PT")
        }
        val resultado = tts?.setLanguage(idioma)
        if (resultado == TextToSpeech.LANG_MISSING_DATA ||
            resultado == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.w(TAG, "Idioma ${settings.vozIdioma} indisponível — fallback pt-BR")
            tts?.setLanguage(Locale("pt", "BR"))
        }
        tts?.setSpeechRate(settings.vozVelocidade)
    }

    /** Chamar quando o utilizador muda idioma/velocidade nas Definições. */
    fun recarregarConfiguracoes() {
        aplicarConfiguracoes()
    }

    // ------------------------------------------------------------
    // API PÚBLICA
    // ------------------------------------------------------------

    /**
     * Fala um evento. As variáveis são substituídas no texto padrão.
     *
     * @param evento  qual evento (SUCESSO, FALHA, etc.)
     * @param vars    mapa de variáveis ("MOTIVO" -> "timeout", "X" -> "100")
     */
    fun falar(evento: VoiceEvent, vars: Map<String, String> = emptyMap()) {
        if (!settings.vozAtiva) return
        if (!pronto) {
            Log.d(TAG, "Ignorado (TTS não pronto): ${evento.name}")
            return
        }

        val template = textoPersonalizado(evento) ?: evento.textoPadrao
        val texto = substituir(template, vars)
        val msg = Mensagem(evento, texto)

        when (evento.prioridade) {
            VoiceEvent.Prioridade.CRITICA -> falarCritico(msg)
            VoiceEvent.Prioridade.ALTA    -> falarAlta(msg)
        }
    }

    /**
     * Fala um aviso e espera que termine. Útil antes do USSD, para o aviso
     * "Envio número X começado" não ser cortado pelo início da operação.
     */
    suspend fun falarEEsperar(
        evento: VoiceEvent,
        vars: Map<String, String> = emptyMap()
    ) {
        if (!settings.vozAtiva || !pronto) return

        val template = textoPersonalizado(evento) ?: evento.textoPadrao
        val texto = substituir(template, vars)
        val concluida = CompletableDeferred<Unit>()
        val msg = Mensagem(evento, texto, concluida)

        when (evento.prioridade) {
            VoiceEvent.Prioridade.CRITICA -> falarCritico(msg)
            VoiceEvent.Prioridade.ALTA -> falarAlta(msg)
        }

        // v2.1 — FIX: timeout reduzido de 20s para 5s.
        // O aviso "Envio número X começado" não é crítico — não pode
        // bloquear o motor por 14s como aconteceu no log.
        withTimeoutOrNull(5_000L) { concluida.await() }
    }

    /**
     * Para tudo — usado quando a app fecha ou quando o utilizador desliga a voz.
     */
    fun parar() {
        synchronized(lock) {
            fila.clear()
            criticasPendentes.clear()
            tts?.stop()
            aFalar = false
        }
    }

    /**
     * Marca o início de um USSD. Silencia toda a voz excepto críticas em espera.
     */
    fun iniciarUssd() {
        synchronized(lock) {
            ussdActivo = true
            // 3.6 · o USSD fala primeiro: interrompe-se o que está a ser dito,
            // mas NÃO se deita fora a fila. O envio não espera pela voz; a voz
            // é que espera pelo envio — e depois diz o que ficou por dizer.
            tts?.stop()
            aFalar = false
            // e o que estava em fila continua em fila (já com hora de chegada)
            proximaLocked()
        }
    }

    /**
     * Marca o fim de um USSD. Desbloqueia fila e fala críticas pendentes.
     */
    fun terminarUssd() {
        synchronized(lock) {
            ussdActivo = false
            while (criticasPendentes.isNotEmpty()) {
                val m = criticasPendentes.pollFirst() ?: break
                falarCriticoLocked(m)
            }
            proximaLocked()
        }
    }

    /**
     * Liberta o TTS. Chamar no onDestroy da Activity.
     * Num singleton, isto deve ser raramente chamado.
     */
    fun shutdown() {
        synchronized(lock) {
            fila.clear()
            criticasPendentes.clear()
            tts?.stop()
            aFalar = false
            tts?.shutdown()
            tts = null
            pronto = false
        }
    }

    // ------------------------------------------------------------
    // INTERNO — FILA
    // ------------------------------------------------------------

    private fun falarCritico(msg: Mensagem) {
        synchronized(lock) { falarCriticoLocked(msg) }
    }

    private fun falarCriticoLocked(msg: Mensagem) {
        // 3.6 · a crítica também já não espera pelo fim do USSD: falar não
        // toca no USSD, e uma falha a meio de um envio tem de ser ouvida já.
        // Interrompe o que está a falar e fala já
        tts?.stop()
        aFalar = false
        enfileirarLocked(msg, urgente = true)
    }

    private fun falarAlta(msg: Mensagem) {
        synchronized(lock) {
            // 3.6 · já não se descarta durante o USSD. O envio é prioridade,
            // mas falar não o atrasa: a fila espera e diz quando puder.
            enfileirarLocked(msg, urgente = false)
            proximaLocked()
        }
    }

    private fun enfileirarLocked(msg: Mensagem, urgente: Boolean) {
        if (urgente) {
            fila.addFirst(msg)
        } else {
            fila.addLast(msg)
        }
        if (!aFalar) proximaLocked()
    }

    private fun proximaLocked() {
        if (aFalar) return
        // 3.6 · fala-se mesmo com USSD em curso. A voz não bloqueia nada do
        // motor; se atrapalhar, o operador desliga a voz nas Definições.
        while (fila.isNotEmpty()) {
            val msg = fila.pollFirst() ?: return
            val utteranceId = "syrex_${System.nanoTime()}"
            msg.concluida?.let { conclusoes[utteranceId] = it }
            val resultado = tts?.speak(msg.texto, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (resultado == TextToSpeech.ERROR) {
                concluirUtterance(utteranceId)
                Log.w(TAG, "speak() falhou — texto='${msg.texto}'")
                aFalar = false
                continue
            } else {
                aFalar = true
                return
            }
        }
    }

    private fun concluirUtterance(utteranceId: String?) {
        if (utteranceId == null) return
        conclusoes.remove(utteranceId)?.complete(Unit)
    }

    // ------------------------------------------------------------
    // INTERNO — TEXTO
    // ------------------------------------------------------------

    @Suppress("UNUSED_PARAMETER")
    private fun textoPersonalizado(evento: VoiceEvent): String? {
        return null
    }

    private fun substituir(template: String, vars: Map<String, String>): String {
        var t = template
        for ((k, v) in vars) {
            t = t.replace("{$k}", v)
        }
        return t
    }
}
