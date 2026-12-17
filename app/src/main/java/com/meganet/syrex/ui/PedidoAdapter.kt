package com.meganet.syrex.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.meganet.syrex.R
import com.meganet.syrex.model.Pedido
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.ErrorTranslator
import com.meganet.syrex.util.Formatters

/**
 * Adapter do RecyclerView da aba Pedidos.
 *
 * Mostra faixa lateral colorida + ícone + ref + badge + descrição + diagnóstico humano
 * + SIM/número + hora/duração. Toque abre detalhe; toque longo copia número e resumo.
 */
class PedidoAdapter(
    private val onItemClick: (Pedido) -> Unit = {},
    private val onItemLongClick: (Pedido) -> Unit = {}
) : RecyclerView.Adapter<PedidoAdapter.VH>() {

    private val lista = mutableListOf<Pedido>()

    fun submit(novos: List<Pedido>) {
        lista.clear()
        lista.addAll(novos)
        notifyDataSetChanged()
    }

    /**
     * 3.2 · a mesma linha de Pedidos, para o Início (3 pedidos recentes).
     * O Início não tem RecyclerView próprio: infla a linha e liga os mesmos campos.
     */
    fun linhaPara(parent: ViewGroup, p: Pedido): View {
        val vista = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_pedido, parent, false)
        VH(vista).bind(p)
        return vista
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_pedido, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(lista[position])
    }

    override fun getItemCount(): Int = lista.size

    inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val viewStatusRibbon: View = itemView.findViewById(R.id.viewStatusRibbon)
        private val cardIcone: MaterialCardView = itemView.findViewById(R.id.cardIcone)
        private val cardBadge: MaterialCardView = itemView.findViewById(R.id.cardBadge)
        private val tvItemIcone: TextView = itemView.findViewById(R.id.tvItemIcone)
        private val tvItemRef: TextView = itemView.findViewById(R.id.tvItemRef)
        private val tvItemBadge: TextView = itemView.findViewById(R.id.tvItemBadge)
        private val tvItemDescricao: TextView = itemView.findViewById(R.id.tvItemDescricao)
        private val tvItemMotivoCurto: TextView = itemView.findViewById(R.id.tvItemMotivoCurto)
        private val tvItemSimNumero: TextView = itemView.findViewById(R.id.tvItemSimNumero)
        private val tvItemHora: TextView = itemView.findViewById(R.id.tvItemHora)

        fun bind(p: Pedido) {
            val ctx = itemView.context

            tvItemRef.text = p.ref
            tvItemDescricao.text = descricao(p)
            tvItemSimNumero.text = "SIM ${p.sim} · ${Formatters.numeroCompleto(p.numero)}"

            val duracao = ErrorTranslator.formatarDuracao(p.criadoEm, p.concluidoEm)
            tvItemHora.text = if (duracao.isNotBlank()) {
                "${Formatters.hora(p.criadoEm)} · $duracao"
            } else {
                Formatters.hora(p.criadoEm)
            }

            val maxRetries = try { SyrexSettings(ctx).appMaxRetries } catch (_: Exception) { 2 }
            val tentativaSuffix = when {
                p.erroIgual -> " · Final"
                p.tentativas > 1 -> " · T${p.tentativas}/$maxRetries"
                else -> ""
            }
            val (icone, texto, corRes) = when (p.status) {
                Pedido.Status.OK ->
                    Triple("✓", "Sucesso", R.color.syrex_success)
                Pedido.Status.ERRO ->
                    Triple("✕", "Falha", R.color.syrex_error)
                Pedido.Status.LIMITE ->
                    Triple("⚠", "Limite", R.color.syrex_warning)
                Pedido.Status.AGUARDA_CREDITO ->
                    Triple("💳", "Aguarda crédito", R.color.syrex_warning)
                Pedido.Status.AGUARDA_LIMITE ->
                    Triple("⏸", "Aguarda limite", R.color.syrex_warning)
                Pedido.Status.INDETERMINADO ->
                    Triple("?", "Indeterminado", R.color.syrex_warning)
                Pedido.Status.PENDENTE ->
                    Triple("◔", "Na fila", R.color.syrex_info)
                Pedido.Status.RESERVADO,
                Pedido.Status.INICIANDO,
                Pedido.Status.PROCESSANDO ->
                    Triple("⚡", "A enviar", R.color.syrex_accent)
            }

            val cor = ContextCompat.getColor(ctx, corRes)
            viewStatusRibbon.setBackgroundColor(cor)
            tvItemIcone.text = icone
            tvItemIcone.setTextColor(cor)
            tvItemBadge.text = texto + tentativaSuffix
            tvItemBadge.setTextColor(cor)

            // Diagnóstico humano claro em erros, indeterminados, limite ou notas de entrega
            val ehProblema = p.status == Pedido.Status.ERRO ||
                p.status == Pedido.Status.INDETERMINADO ||
                p.status == Pedido.Status.LIMITE ||
                p.status == Pedido.Status.AGUARDA_CREDITO ||
                p.status == Pedido.Status.AGUARDA_LIMITE
            val notaOk = if (p.status == Pedido.Status.OK && p.motivo.isNotBlank()) {
                ErrorTranslator.traduzirMotivoTexto(p.motivo)
            } else ""
            val textoResumo = if (ehProblema) {
                val r = ErrorTranslator.resumoCurto(p)
                val passoInfo = if (p.passoOndeFalhou > 0 && !r.contains("passo ${p.passoOndeFalhou}")) {
                    " · Passo ${p.passoOndeFalhou}"
                } else ""
                r + passoInfo
            } else notaOk

            if (textoResumo.isNotBlank()) {
                tvItemMotivoCurto.visibility = View.VISIBLE
                tvItemMotivoCurto.text = if (ehProblema) "↳ $textoResumo" else "✓ $textoResumo"
                tvItemMotivoCurto.setTextColor(
                    if (p.status == Pedido.Status.ERRO) ContextCompat.getColor(ctx, R.color.syrex_error)
                    else if (ehProblema) ContextCompat.getColor(ctx, R.color.syrex_warning)
                    else ContextCompat.getColor(ctx, R.color.syrex_on_surface_variant)
                )
            } else {
                tvItemMotivoCurto.visibility = View.GONE
            }

            // Fundo do ícone e do badge: mesma cor, ~15% de opacidade
            val fundo = ColorUtils.setAlphaComponent(cor, 40)
            cardIcone.setCardBackgroundColor(fundo)
            cardBadge.setCardBackgroundColor(fundo)

            itemView.setOnClickListener { onItemClick(p) }
            itemView.setOnLongClickListener {
                onItemLongClick(p)
                true
            }

            // Animação suave de entrada para transferências/pedidos (só na primeira exibição,
            // para evitar flicker ao reciclar vistas durante o scroll).
            if (itemView.tag != p.ref) {
                itemView.tag = p.ref
                itemView.alpha = 0f
                itemView.animate().alpha(1f).setDuration(180).start()
            } else {
                itemView.alpha = 1f
            }
        }

        private fun descricao(p: Pedido): String = when (p.tipoPacote) {
            TipoPacote.DIARIO -> "Transferência de ${Formatters.mb(p.mb)} MB"
            TipoPacote.SEMANAL -> "Pacote semanal · ${p.precoMT} MT"
            TipoPacote.MENSAL -> "Pacote mensal · ${p.precoMT} MT"
            TipoPacote.TRANSFER_MT -> "Transferência de ${p.mb} MT"
        }
    }
}
