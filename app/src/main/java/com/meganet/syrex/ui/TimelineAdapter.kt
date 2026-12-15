package com.meganet.syrex.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.meganet.syrex.R
import com.meganet.syrex.util.TimelineEvent

class TimelineAdapter : ListAdapter<TimelineEvent, TimelineAdapter.VH>(DIFF) {

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<TimelineEvent>() {
            override fun areItemsTheSame(a: TimelineEvent, b: TimelineEvent) =
                a.hora == b.hora && a.tipo == b.tipo
            override fun areContentsTheSame(a: TimelineEvent, b: TimelineEvent) = a == b
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_timeline, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ev = getItem(position)
        val isLast = position == itemCount - 1
        holder.bind(ev, isLast)
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        private val bullet: View = view.findViewById(R.id.bulletTimeline)
        private val linha: View = view.findViewById(R.id.linhaTimeline)
        private val tvHora: TextView = view.findViewById(R.id.tvTimelineHora)
        private val tvTitulo: TextView = view.findViewById(R.id.tvTimelineTitulo)
        private val tvDetalhe: TextView = view.findViewById(R.id.tvTimelineDetalhe)

        fun bind(ev: TimelineEvent, isLast: Boolean) {
            val ctx = itemView.context

            tvHora.text = ev.hora
            tvTitulo.text = ev.tituloHumano()

            val detalhe = ev.linhaDetalhe()
            if (detalhe != null) {
                tvDetalhe.visibility = View.VISIBLE
                tvDetalhe.text = detalhe
            } else {
                tvDetalhe.visibility = View.GONE
            }

            val corRes = when (ev.categoria()) {
                TimelineEvent.Categoria.SUCESSO -> R.color.syrex_success
                TimelineEvent.Categoria.ERRO -> R.color.syrex_error
                TimelineEvent.Categoria.AVISO -> R.color.syrex_warning
                TimelineEvent.Categoria.INFO -> R.color.syrex_primary
                TimelineEvent.Categoria.NEUTRO -> R.color.syrex_on_surface_variant
            }
            val cor = ContextCompat.getColor(ctx, corRes)
            bullet.setBackgroundColor(cor)
            tvTitulo.setTextColor(cor)

            if (isLast) {
                linha.visibility = View.INVISIBLE
            } else {
                linha.visibility = View.VISIBLE
            }
        }
    }
}
