package com.meganet.syrex.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.meganet.syrex.R
import com.meganet.syrex.model.Pedido
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.util.ErrorTranslator
import com.meganet.syrex.util.Formatters

/**
 * Adapter da lista de erros na ErrorsActivity.
 * Zero impacto no motor — só lê Pedido e delega ações para callbacks.
 */
class ErrorsAdapter(
    private val onRetry: (Pedido) -> Unit,
    private val onAbrirPerfil: (Pedido) -> Unit,
    private val onConsultarSaldo: (Pedido) -> Unit,
    private val onAumentarTimeout: (Pedido) -> Unit,
    private val onAbrirSettings: (Pedido) -> Unit,
    private val onAbrirTimeline: (Pedido) -> Unit = {},
    private val onCopiarErro: (Pedido) -> Unit = {}
) : ListAdapter<Pedido, ErrorsAdapter.VH>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<Pedido>() {
            override fun areItemsTheSame(a: Pedido, b: Pedido) = a.ref == b.ref
            override fun areContentsTheSame(a: Pedido, b: Pedido) = a == b
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_error, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(getItem(position))
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        private val viewRibbon: View = view.findViewById(R.id.viewErroRibbon)
        private val card: MaterialCardView = view.findViewById(R.id.cardErro)
        private val tvTempo: TextView = view.findViewById(R.id.tvErroTempo)
        private val tvRef: TextView = view.findViewById(R.id.tvErroRef)
        private val tvContexto: TextView = view.findViewById(R.id.tvErroContexto)
        private val btnTimeline: TextView = view.findViewById(R.id.btnErroTimeline)
        private val btnCopiar: TextView = view.findViewById(R.id.btnErroCopiar)
        private val tvTitulo: TextView = view.findViewById(R.id.tvErroTitulo)
        private val tvDetalhe: TextView = view.findViewById(R.id.tvErroDetalhe)
        private val tvEcraHeader: TextView = view.findViewById(R.id.tvEcraHeader)
        private val tvEcra: TextView = view.findViewById(R.id.tvEcraCapturado)
        private val boxSugestao: View = view.findViewById(R.id.boxSugestao)
        private val tvSugestao: TextView = view.findViewById(R.id.tvErroSugestao)
        private val btnPrimaria: MaterialButton = view.findViewById(R.id.btnErroPrimaria)
        private val btnSecundaria: MaterialButton = view.findViewById(R.id.btnErroSecundaria)

        fun bind(p: Pedido) {
            val ctx = itemView.context
            val t = ErrorTranslator.traduzir(p)

            val duracao = ErrorTranslator.formatarDuracao(p.criadoEm, p.concluidoEm)
            tvTempo.text = if (duracao.isNotBlank()) {
                "${Formatters.horaComSegundos(p.criadoEm)} · $duracao"
            } else {
                Formatters.horaComSegundos(p.criadoEm)
            }
            tvRef.text = p.ref

            val volTxt = when (p.tipoPacote) {
                TipoPacote.DIARIO -> "${Formatters.mb(p.mb)} MB"
                TipoPacote.TRANSFER_MT -> "${p.mb} MT"
                else -> "${p.precoMT} MT"
            }
            val passoTxt = if (p.passoOndeFalhou > 0) " · Passo ${p.passoOndeFalhou}" else ""
            tvContexto.text = "SIM ${p.sim} · ${Formatters.numeroCompleto(p.numero)} · $volTxt$passoTxt"

            btnTimeline.setOnClickListener { onAbrirTimeline(p) }
            btnCopiar.setOnClickListener { onCopiarErro(p) }

            val iconeCat = when (t.corCategoria) {
                ErrorTranslator.Categoria.ERRO -> "✕ "
                ErrorTranslator.Categoria.INDETERMINADO -> "? "
                ErrorTranslator.Categoria.LIMITE -> "⚠ "
            }
            tvTitulo.text = iconeCat + t.titulo
            tvDetalhe.text = t.detalhe

            // Cor do ribbon lateral + título conforme categoria
            val cor = when (t.corCategoria) {
                ErrorTranslator.Categoria.ERRO -> ContextCompat.getColor(ctx, R.color.syrex_error)
                ErrorTranslator.Categoria.INDETERMINADO -> ContextCompat.getColor(ctx, R.color.syrex_warning)
                ErrorTranslator.Categoria.LIMITE -> ContextCompat.getColor(ctx, R.color.syrex_warning)
            }
            viewRibbon.setBackgroundColor(cor)
            tvTitulo.setTextColor(cor)

            // Ecrã capturado (só se existir texto)
            val textoEcra = p.ultimoTextoEcra.ifBlank { p.erroTexto }
            if (textoEcra.isNotBlank()) {
                tvEcraHeader.visibility = View.VISIBLE
                tvEcra.visibility = View.VISIBLE
                tvEcra.text = textoEcra
            } else {
                tvEcraHeader.visibility = View.GONE
                tvEcra.visibility = View.GONE
            }

            // Sugestão (se existir)
            if (!t.sugestao.isNullOrBlank()) {
                boxSugestao.visibility = View.VISIBLE
                tvSugestao.text = t.sugestao
            } else {
                boxSugestao.visibility = View.GONE
            }

            // Botões
            configurarBotao(btnPrimaria, t.acaoPrimaria) { acao ->
                dispatch(acao, p)
            }
            configurarBotao(btnSecundaria, t.acaoSecundaria) { acao ->
                dispatch(acao, p)
            }
        }

        private fun dispatch(acao: ErrorTranslator.Acao, p: Pedido) {
            when (acao) {
                ErrorTranslator.Acao.RETRY -> onRetry(p)
                ErrorTranslator.Acao.ABRIR_PERFIL -> onAbrirPerfil(p)
                ErrorTranslator.Acao.CONSULTAR_SALDO -> onConsultarSaldo(p)
                ErrorTranslator.Acao.AUMENTAR_TIMEOUT -> onAumentarTimeout(p)
                ErrorTranslator.Acao.ABRIR_SETTINGS -> onAbrirSettings(p)
                ErrorTranslator.Acao.NENHUMA -> Unit
            }
        }

        private fun configurarBotao(
            btn: MaterialButton,
            acao: ErrorTranslator.Acao,
            onClick: (ErrorTranslator.Acao) -> Unit
        ) {
            if (acao == ErrorTranslator.Acao.NENHUMA) {
                btn.visibility = View.GONE
                return
            }
            btn.visibility = View.VISIBLE
            btn.text = labelAcao(acao)
            btn.setOnClickListener { onClick(acao) }
        }

        private fun labelAcao(acao: ErrorTranslator.Acao): String = when (acao) {
            ErrorTranslator.Acao.RETRY -> "↻ Retry"
            ErrorTranslator.Acao.ABRIR_PERFIL -> "✎ Perfil"
            ErrorTranslator.Acao.CONSULTAR_SALDO -> "📊 Consultar"
            ErrorTranslator.Acao.AUMENTAR_TIMEOUT -> "⚙ Aumentar"
            ErrorTranslator.Acao.ABRIR_SETTINGS -> "⚙ Definições"
            ErrorTranslator.Acao.NENHUMA -> ""
        }
    }
}
