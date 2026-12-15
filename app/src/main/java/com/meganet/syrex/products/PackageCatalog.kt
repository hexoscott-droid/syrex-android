package com.meganet.syrex.products

import android.content.Context
import com.meganet.syrex.model.TipoPacote

/**
 * Catálogo centralizado de pacotes.
 *
 * Fase "catálogo editável":
 *  - `SEMANAL` / `MENSAL` continuam a ser o **default hardcoded**
 *    (usado no primeiro arranque e no reset).
 *  - Os métodos públicos (`porId`, `porTipoEPreco`, `porTipoEOpcao`,
 *    `listaPorTipo`, `todos`) delegam no [PackageStore], que devolve
 *    o catálogo editado pelo utilizador (se existir) ou o default.
 *
 * IMPORTANTE: para que a delegação funcione, é preciso inicializar
 * o PackageStore uma vez com o contexto da app:
 *
 *     PackageCatalog.init(context)
 *
 * Isto é feito no `MainActivity.onCreate()`. Se não for inicializado,
 * os métodos devolvem o default (comportamento original).
 */
object PackageCatalog {

    // ════════════════════════════════════════════════════════
    // DEFAULT (hardcoded — primeiro arranque / reset)
    // ════════════════════════════════════════════════════════

    val SEMANAL: List<PackageProduct> = listOf(
        PackageProduct("SEM_30MT", TipoPacote.SEMANAL, 30, 600, "600 MB", 7, "4", "1"),
        PackageProduct("SEM_50MT", TipoPacote.SEMANAL, 50, 1485, "1.45 GB", 7, "4", "2"),
        PackageProduct("SEM_75MT", TipoPacote.SEMANAL, 75, 2200, "2.20 GB", 7, "4", "3"),
        PackageProduct("SEM_100MT", TipoPacote.SEMANAL, 100, 2980, "2.91 GB", 7, "4", "4"),
        PackageProduct("SEM_150MT", TipoPacote.SEMANAL, 150, 4465, "4.36 GB", 7, "4", "5"),
        PackageProduct("SEM_200MT", TipoPacote.SEMANAL, 200, 6656, "6.50 GB", 7, "4", "6"),
        PackageProduct("SEM_300MT", TipoPacote.SEMANAL, 300, 9994, "9.76 GB", 7, "4", "7")
    )

    val MENSAL: List<PackageProduct> = listOf(
        PackageProduct("MEN_100MT", TipoPacote.MENSAL, 100, 2048, "2.00 GB", 30, "5", "1"),
        PackageProduct("MEN_120MT", TipoPacote.MENSAL, 120, 4301, "4.20 GB", 30, "5", "2"),
        PackageProduct("MEN_200MT", TipoPacote.MENSAL, 200, 5939, "5.80 GB", 30, "5", "3"),
        PackageProduct("MEN_300MT", TipoPacote.MENSAL, 300, 8909, "8.70 GB", 30, "5", "4"),
        PackageProduct("MEN_500MT", TipoPacote.MENSAL, 500, 16589, "16.20 GB", 30, "5", "5"),
        PackageProduct("MEN_1000MT", TipoPacote.MENSAL, 1000, 33280, "32.50 GB", 30, "5", "6"),
        PackageProduct("MEN_1500MT", TipoPacote.MENSAL, 1500, 49869, "48.70 GB", 30, "5", "7")
    )

    // ════════════════════════════════════════════════════════
    // DELEGAÇÃO PARA O STORE
    // ════════════════════════════════════════════════════════

    @Volatile
    private var store: PackageStore? = null

    /** Chamar uma vez no `MainActivity.onCreate()`. Seguro chamar várias vezes. */
    fun init(context: Context) {
        if (store == null) {
            synchronized(this) {
                if (store == null) {
                    store = PackageStore(context.applicationContext)
                }
            }
        }
    }

    private fun s(): PackageStore? = store

    /**
     * Devolve a lista por tipo.
     * Se o store estiver inicializado → pode ser a lista editada.
     * Se não → default.
     */
    fun listaPorTipo(tipo: TipoPacote): List<PackageProduct>? = when (tipo) {
        TipoPacote.SEMANAL -> s()?.lista(TipoPacote.SEMANAL) ?: SEMANAL
        TipoPacote.MENSAL  -> s()?.lista(TipoPacote.MENSAL)  ?: MENSAL
        TipoPacote.DIARIO  -> null
        TipoPacote.TRANSFER_MT -> null
    }

    fun porId(id: String?): PackageProduct? {
        if (id.isNullOrBlank()) return null
        val procura = id.trim().uppercase()

        // Se o store já está inicializado, ele é a fonte única de verdade
        // (evita ressuscitar pacotes que o admin removeu do catálogo)
        val storeAtual = s()
        if (storeAtual != null) {
            return storeAtual.porId(procura)
        }

        // Fallback directo ao default apenas se o store não estiver inicializado (ex.: testes)
        return (SEMANAL + MENSAL).firstOrNull { it.id == procura }
    }

    fun porTipoEPreco(tipo: TipoPacote, precoMT: Int): PackageProduct? {
        s()?.porTipoEPreco(tipo, precoMT)?.let { return it }
        val lista = listaPorTipo(tipo) ?: return null
        return lista.firstOrNull { it.precoMT == precoMT && it.disponivel }
    }

    fun porTipoEOpcao(tipo: TipoPacote, opcao: String): PackageProduct? {
        s()?.porTipoEOpcao(tipo, opcao)?.let { return it }
        val lista = listaPorTipo(tipo) ?: return null
        return lista.firstOrNull { it.opcaoNoSubmenu == opcao && it.disponivel }
    }

    fun todos(): List<PackageProduct> =
        (listaPorTipo(TipoPacote.SEMANAL) ?: SEMANAL) +
        (listaPorTipo(TipoPacote.MENSAL)  ?: MENSAL)

    fun validar(tipo: TipoPacote, precoMT: Int): String? {
        if (tipo == TipoPacote.DIARIO) return null
        val lista = listaPorTipo(tipo) ?: return "tipo_sem_catalogo"
        val hit = lista.firstOrNull { it.precoMT == precoMT }
            ?: return "produto_inexistente"
        if (!hit.disponivel) return "produto_indisponivel"
        return null
    }
}
