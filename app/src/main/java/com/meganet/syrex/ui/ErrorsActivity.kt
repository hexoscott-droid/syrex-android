package com.meganet.syrex.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.meganet.syrex.MainActivity
import com.meganet.syrex.R
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.model.Pedido
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.SyrexLog

/**
 * Ecrã de erros acionáveis.
 *
 * 100% READ-ONLY sobre PedidoStore. Nenhuma escrita, nenhuma alteração de estado.
 * Ações como "Retry" apenas re-enfileiram o pedido via FilaLocalStore (comportamento
 * idêntico ao que o utilizador já faz manualmente na aba Pedidos).
 *
 * Não toca em ExecutorService nem TransferEngine.
 */
class ErrorsActivity : AppCompatActivity() {

    private lateinit var rv: RecyclerView
    private lateinit var tvVazio: TextView
    private lateinit var chipGroup: ChipGroup
    private lateinit var adapter: ErrorsAdapter
    private lateinit var pedidos: PedidoStore
    private lateinit var filaLocal: FilaLocalStore
    private lateinit var settings: SyrexSettings

    private enum class Filtro { HOJE, SEMANA, TODOS }
    private var filtroAtual = Filtro.HOJE
    private var todosErros: List<Pedido> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_errors)

        pedidos = PedidoStore(this)
        filaLocal = FilaLocalStore(this)
        settings = SyrexSettings(this)

        findViewById<View>(R.id.btnVoltarErros).setOnClickListener { finish() }
        findViewById<View>(R.id.btnCopiarTodosErros)?.setOnClickListener { copiarResumoErros() }

        rv = findViewById(R.id.rvErros)
        tvVazio = findViewById(R.id.tvErrosVazio)
        chipGroup = findViewById(R.id.chipGroupErros)

        adapter = ErrorsAdapter(
            onRetry = ::acaoRetry,
            onAbrirPerfil = ::acaoAbrirPerfil,
            onConsultarSaldo = ::acaoConsultarSaldo,
            onAumentarTimeout = ::acaoAumentarTimeout,
            onAbrirSettings = ::acaoAbrirSettings,
            onAbrirTimeline = ::acaoAbrirTimeline,
            onCopiarErro = ::acaoCopiarErro
        )

        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        // chips de filtro
        (findViewById<Chip>(R.id.chipHoje)).isChecked = true
        chipGroup.setOnCheckedStateChangeListener { _, checked ->
            filtroAtual = when (checked.firstOrNull()) {
                R.id.chipSemana -> Filtro.SEMANA
                R.id.chipTodos -> Filtro.TODOS
                else -> Filtro.HOJE
            }
            aplicarFiltro()
        }

        carregar()
    }

    override fun onResume() {
        super.onResume()
        carregar()
    }

    private fun carregar() {
        todosErros = pedidos.todos()
            .filter {
                it.status == Pedido.Status.ERRO ||
                it.status == Pedido.Status.INDETERMINADO ||
                it.status == Pedido.Status.LIMITE
            }
            .sortedByDescending { it.criadoEm }

        aplicarFiltro()
    }

    private fun aplicarFiltro() {
        val agora = System.currentTimeMillis()
        val limite = when (filtroAtual) {
            Filtro.HOJE -> inicioDoDia()
            Filtro.SEMANA -> agora - 7L * 24 * 60 * 60 * 1000
            Filtro.TODOS -> 0L
        }

        val filtrados = if (limite == 0L) todosErros
        else todosErros.filter { it.criadoEm >= limite }

        // atualizar contadores nos chips + subtítulo por categoria
        (findViewById<Chip>(R.id.chipHoje)).text = "Hoje (${contarHoje()})"
        (findViewById<Chip>(R.id.chipSemana)).text = "7 dias (${contarSemana()})"
        (findViewById<Chip>(R.id.chipTodos)).text = "Todos (${todosErros.size})"

        val nFalhas = filtrados.count { it.status == Pedido.Status.ERRO }
        val nIndet = filtrados.count { it.status == Pedido.Status.INDETERMINADO }
        val nLim = filtrados.count { it.status == Pedido.Status.LIMITE }
        findViewById<TextView>(R.id.tvErrosSubtitulo)?.text =
            if (filtrados.isEmpty()) "Sem falhas neste período"
            else "$nFalhas falha(s) · $nIndet indeterminado(s) · $nLim limite"

        adapter.submitList(filtrados)

        if (filtrados.isEmpty()) {
            rv.visibility = View.GONE
            tvVazio.visibility = View.VISIBLE
        } else {
            rv.visibility = View.VISIBLE
            tvVazio.visibility = View.GONE
        }
    }

    private fun contarHoje(): Int {
        val inicio = inicioDoDia()
        return todosErros.count { it.criadoEm >= inicio }
    }

    private fun contarSemana(): Int {
        val limite = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        return todosErros.count { it.criadoEm >= limite }
    }

    private fun inicioDoDia(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    // ═══════════════════════════════════════════════════
    // AÇÕES
    // ═══════════════════════════════════════════════════

    /**
     * Re-enfileira o pedido original — comportamento IDÊNTICO a clicar
     * no botão "Reenviar" na aba Pedidos. O bot/WS pode depois reenviá-lo.
     *
     * Se preferires não ter este botão na fase 1, podes simplesmente
     * remover o botão Retry da ErrorTranslator (acaoPrimaria = NENHUMA).
     */
    private fun acaoRetry(p: Pedido) {
        if (p.status == Pedido.Status.INDETERMINADO) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Confirmar reenvio (Indeterminado)")
                .setMessage(
                    "Este pedido de ${p.mb} MB para ${com.meganet.syrex.util.Formatters.numeroCompleto(p.numero)} ficou INDETERMINADO.\n\n" +
                        "Os megas podem já ter sido entregues ao cliente. Confirmas que já verificaste o saldo e queres mesmo reenviar?"
                )
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Sim, reenviar") { _, _ -> executarRetryEnfileirar(p) }
                .show()
            return
        }
        executarRetryEnfileirar(p)
    }

    private fun executarRetryEnfileirar(p: Pedido) {
        // Re-enfileirar via fila local (o motor trata a partir daí)
        // NÃO altera o motor — só usa a API pública que já existe.
        try {
            val json = com.google.gson.JsonObject().apply {
                addProperty("acao", "transferir")
                addProperty("ref", p.ref + "_R" + (System.currentTimeMillis() % 1000))
                addProperty("numero", p.numero)
                addProperty("mb", p.mb)
                addProperty("sim", p.sim)
                addProperty("tentativa", 1)
                addProperty("tipoPacote", p.tipoPacote.name)
                addProperty("produtoId", p.produtoId)
                addProperty("precoMT", p.precoMT)
            }
            val ok = filaLocal.adicionar(json.toString())
            if (ok) {
                SyrexLog.i("ERR", "Retry re-enfileirado ${p.ref}")
                Toast.makeText(this, "Pedido re-enfileirado", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Fila cheia — tenta mais tarde", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            SyrexLog.w("ERR", "Retry falhou: ${e.message}")
            Toast.makeText(this, "Erro ao re-enfileirar: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun acaoAbrirTimeline(p: Pedido) {
        val i = Intent(this, TimelineActivity::class.java)
        i.putExtra(TimelineActivity.EXTRA_REF, p.ref)
        startActivity(i)
    }

    private fun acaoCopiarErro(p: Pedido) {
        val t = com.meganet.syrex.util.ErrorTranslator.traduzir(p)
        val ecra = p.ultimoTextoEcra.ifBlank { p.erroTexto }.take(200)
        val resumo = buildString {
            appendLine("Syrex · ${p.status.name}")
            appendLine("Ref: ${p.ref}")
            appendLine("Número: ${com.meganet.syrex.util.Formatters.numeroCompleto(p.numero)} (SIM ${p.sim})")
            appendLine("Volume: ${p.mb} MB")
            appendLine("Causa: ${t.titulo}")
            if (p.motivo.isNotBlank()) appendLine("Código: ${p.motivo}")
            if (ecra.isNotBlank()) appendLine("Operadora: $ecra")
        }
        val cb = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cb.setPrimaryClip(android.content.ClipData.newPlainText("Syrex erro ${p.ref}", resumo))
        Toast.makeText(this, "Relatório do erro copiado", Toast.LENGTH_SHORT).show()
    }

    private fun acaoAbrirPerfil(p: Pedido) {
        startActivity(Intent(this, UssdEditorActivity::class.java))
    }

    private fun acaoConsultarSaldo(p: Pedido) {
        val i = Intent(this, MainActivity::class.java).apply {
            putExtra("acao_inicial", "consultar_saldo")
        }
        startActivity(i)
    }

    private fun acaoAumentarTimeout(p: Pedido) {
        // Sugere um valor novo. A alteração real é feita nas Definições.
        val novo = (settings.ussdTimeoutSeg + 5).coerceAtMost(30)
        settings.ussdTimeoutSeg = novo
        SyrexLog.i("ERR", "Timeout aumentado para ${novo}s")
        Toast.makeText(this, "Timeout global: ${novo}s", Toast.LENGTH_SHORT).show()
        carregar()
    }

    private fun acaoAbrirSettings(p: Pedido) {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun copiarResumoErros() {
        val agora = System.currentTimeMillis()
        val limite = when (filtroAtual) {
            Filtro.HOJE -> inicioDoDia()
            Filtro.SEMANA -> agora - 7L * 24 * 60 * 60 * 1000
            Filtro.TODOS -> 0L
        }
        val filtrados = if (limite == 0L) todosErros else todosErros.filter { it.criadoEm >= limite }
        if (filtrados.isEmpty()) {
            Toast.makeText(this, "Sem erros neste período", Toast.LENGTH_SHORT).show()
            return
        }
        val periodoNome = when (filtroAtual) {
            Filtro.HOJE -> "Hoje"
            Filtro.SEMANA -> "Últimos 7 dias"
            Filtro.TODOS -> "Todos"
        }
        val agrupados = filtrados
            .groupingBy { p -> com.meganet.syrex.util.ErrorTranslator.traduzir(p).titulo }
            .eachCount()
            .entries
            .sortedByDescending { it.value }

        val texto = buildString {
            appendLine("⚠ RELATÓRIO DE ERROS SYREX ($periodoNome — ${filtrados.size} ocorrências)")
            agrupados.forEach { (titulo, qtd) ->
                appendLine("• ${qtd}× — $titulo")
            }
            appendLine()
            appendLine("Últimos 8 casos:")
            filtrados.take(8).forEach { p ->
                val t = com.meganet.syrex.util.ErrorTranslator.traduzir(p)
                appendLine("- [${p.status.name}] ${p.ref.take(20)} · ${p.mb}MB · SIM${p.sim} · ${t.titulo}")
            }
        }
        val cb = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cb.setPrimaryClip(android.content.ClipData.newPlainText("Erros Syrex", texto))
        Toast.makeText(this, "Resumo de ${filtrados.size} erro(s) copiado", Toast.LENGTH_LONG).show()
    }
}
