package com.meganet.syrex.util

/**
 * Estado "ao vivo" da operação em curso.
 *
 * REGRAS DE SEGURANÇA:
 *  - 100% in-memory. Nada é persistido. Reinício limpa tudo.
 *  - @Volatile em todos os campos — escritas do motor são atómicas.
 *  - Nenhum lock, nenhum suspend, nenhuma coroutine.
 *  - Se ninguém escrever, nada acontece. Se ninguém ler, nada acontece.
 *
 * USO NO MOTOR (fire-and-forget):
 *   LiveState.iniciar("JOB_x", 7)
 *   LiveState.passo(3, "Quantidade MB")
 *   LiveState.acao("a colar: 600")
 *   LiveState.ecra("Menu… 1. WFTTI…")
 *   LiveState.terminar()
 *
 * USO NA UI (polling):
 *   if (LiveState.estaAtivo()) { renderizar(LiveState.snapshot()) }
 */
object LiveState {

    /** Se há operação em curso agora. */
    @Volatile var ativo: Boolean = false
        private set

    /** Referência do pedido em execução. */
    @Volatile var ref: String = ""
        private set

    /** Passo actual (1-based). 0 = ainda não começou. */
    @Volatile var passoAtual: Int = 0
        private set

    /** Número total de passos esperados. */
    @Volatile var passoTotal: Int = 0
        private set

    /** Descrição do passo (ex: "Quantidade MB"). */
    @Volatile var passoDescricao: String = ""
        private set

    /** Acção actual (ex: "a colar: 600", "a clicar enviar"). */
    @Volatile var acao: String = ""
        private set

    /** Último texto capturado do ecrã USSD. */
    @Volatile var ultimoEcra: String = ""
        private set

    /** Timestamp do início (System.currentTimeMillis). */
    @Volatile var iniciadoEm: Long = 0L
        private set

    /** Timestamp do último update. UI usa isto para detectar travamento. */
    @Volatile var ultimoUpdateEm: Long = 0L
        private set

    /** Timestamp em que expira o timeout do passo actual (0 = não há). */
    @Volatile var timeoutEm: Long = 0L
        private set

    /** Se não há updates há mais de 30s, consideramos travado. */
    private const val STALE_MS = 30_000L

    /**
     * Devolve true se há operação em curso E ainda está fresca.
     * Se o motor morreu sem chamar `terminar()`, isto retorna false após 30s.
     */
    fun estaAtivo(): Boolean {
        if (!ativo) return false
        val agora = System.currentTimeMillis()
        return ultimoUpdateEm > 0 && (agora - ultimoUpdateEm) < STALE_MS
    }

    fun idadeMs(): Long {
        if (iniciadoEm <= 0) return 0
        return System.currentTimeMillis() - iniciadoEm
    }

    fun desdeUltimoUpdateMs(): Long {
        if (ultimoUpdateEm <= 0) return 0
        return System.currentTimeMillis() - ultimoUpdateEm
    }

    fun timeoutRestanteMs(): Long {
        if (timeoutEm <= 0) return 0
        val rest = timeoutEm - System.currentTimeMillis()
        return if (rest > 0) rest else 0
    }

    // ─────────── WRITES (motor) ───────────

    fun iniciar(novaRef: String, total: Int) {
        this.ref = novaRef
        this.passoTotal = if (total > 0) total else 7
        this.passoAtual = 0
        this.passoDescricao = ""
        this.acao = "a iniciar"
        this.ultimoEcra = ""
        this.timeoutEm = 0
        this.iniciadoEm = System.currentTimeMillis()
        this.ultimoUpdateEm = this.iniciadoEm
        this.ativo = true
    }

    fun passo(n: Int, descricao: String) {
        this.passoAtual = n
        this.passoDescricao = descricao
        this.ultimoUpdateEm = System.currentTimeMillis()
    }

    fun acao(a: String) {
        this.acao = a
        this.ultimoUpdateEm = System.currentTimeMillis()
    }

    fun ecra(texto: String) {
        this.ultimoEcra = texto
        this.ultimoUpdateEm = System.currentTimeMillis()
    }

    fun timeoutEm(ts: Long) {
        this.timeoutEm = ts
        this.ultimoUpdateEm = System.currentTimeMillis()
    }

    fun terminar() {
        this.ativo = false
        this.ultimoUpdateEm = System.currentTimeMillis()
    }

    /** Fórum interno para logs. Não usado pelo motor. */
    fun resumo(): String {
        if (!estaAtivo()) return "inativo"
        return "$ref · passo $passoAtual/$passoTotal · $passoDescricao · $acao"
    }
}
