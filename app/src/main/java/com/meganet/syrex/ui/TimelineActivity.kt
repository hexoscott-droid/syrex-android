package com.meganet.syrex.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.meganet.syrex.R
import com.meganet.syrex.util.AuditLog
import com.meganet.syrex.util.TimelineEvent

/**
 * Ecrã de timeline detalhada de um pedido.
 *
 * Lê do AuditLog (JSONL por dia, já existente desde v2.4).
 * 100% leitura — não altera estado do motor.
 */
class TimelineActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_REF = "ref"
    }

    private lateinit var rv: RecyclerView
    private lateinit var tvVazio: TextView
    private lateinit var tvRefHeader: TextView
    private lateinit var tvContador: TextView
    private lateinit var adapter: TimelineAdapter
    private var refAtual: String = ""
    private var linhasRaw: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_timeline)

        AuditLog.init(this)

        refAtual = intent.getStringExtra(EXTRA_REF)?.trim().orEmpty()
        if (refAtual.isEmpty()) {
            Toast.makeText(this, "Ref inválida", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        findViewById<View>(R.id.btnVoltarTimeline).setOnClickListener { finish() }

        rv = findViewById(R.id.rvTimeline)
        tvVazio = findViewById(R.id.tvTimelineVazio)
        tvRefHeader = findViewById(R.id.tvTimelineRef)
        tvContador = findViewById(R.id.tvTimelineContador)

        tvRefHeader.text = refAtual

        adapter = TimelineAdapter()
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        findViewById<View>(R.id.btnCopiarLogTimeline).setOnClickListener {
            copiarLog()
        }
        findViewById<View>(R.id.btnPartilharLogTimeline)?.setOnClickListener {
            partilharLog()
        }

        preencherResumoPedido()
        carregar()
    }

    private fun preencherResumoPedido() {
        val p = try {
            com.meganet.syrex.data.PedidoStore(this).porRef(refAtual)
        } catch (_: Exception) { null } ?: return

        val card = findViewById<View>(R.id.cardTimelineResumo) ?: return
        val l1 = findViewById<TextView>(R.id.tvTimelineResumoLinha1)
        val l2 = findViewById<TextView>(R.id.tvTimelineResumoLinha2)
        card.visibility = View.VISIBLE

        val dur = com.meganet.syrex.util.ErrorTranslator.formatarDuracao(p.criadoEm, p.concluidoEm)
        val numFmt = com.meganet.syrex.util.Formatters.numeroCompleto(p.numero)
        l1?.text = "${p.icone()} ${p.status.name} · SIM ${p.sim} · ${p.mb} MB · $numFmt"

        val causa = com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(p.motivo)
        val partes = mutableListOf<String>()
        if (dur.isNotBlank()) partes.add("Duração: $dur")
        if (p.passoOndeFalhou > 0) partes.add("Passo ${p.passoOndeFalhou}: ${com.meganet.syrex.util.ErrorTranslator.nomeDoPasso(p.passoOndeFalhou)}")
        if (causa.isNotBlank()) partes.add(causa)
        l2?.text = if (partes.isEmpty()) "Criado em ${com.meganet.syrex.util.Formatters.hora(p.criadoEm)}" else partes.joinToString(" · ")
    }

    private fun partilharLog() {
        val texto = if (linhasRaw.isEmpty()) "Timeline Syrex ($refAtual) — sem eventos registados."
        else "📋 Timeline Syrex ($refAtual)\n\n" + linhasRaw.joinToString("\n")
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Syrex Timeline $refAtual")
            putExtra(Intent.EXTRA_TEXT, texto)
        }
        startActivity(Intent.createChooser(share, "Partilhar timeline"))
    }

    private fun carregar() {
        val linhas = AuditLog.readRef(refAtual, daysBack = 3)
        linhasRaw = linhas

        val eventos = linhas.mapNotNull { TimelineEvent.fromJsonLine(it) }

        if (eventos.isEmpty()) {
            rv.visibility = View.GONE
            tvVazio.visibility = View.VISIBLE
            tvVazio.text = "Sem eventos registados para este pedido.\n\n" +
                "O AuditLog pode não estar ativo, ou o pedido é muito antigo."
            tvContador.text = "0 eventos"
        } else {
            rv.visibility = View.VISIBLE
            tvVazio.visibility = View.GONE
            adapter.submitList(eventos)
            tvContador.text = eventos.size.toString() + " evento(s)"
        }
    }

    private fun copiarLog() {
        if (linhasRaw.isEmpty()) {
            Toast.makeText(this, "Sem log para copiar", Toast.LENGTH_SHORT).show()
            return
        }
        val texto = linhasRaw.joinToString("\n")
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("Syrex log " + refAtual, texto))
        Toast.makeText(this, "Log copiado", Toast.LENGTH_SHORT).show()
    }
}
