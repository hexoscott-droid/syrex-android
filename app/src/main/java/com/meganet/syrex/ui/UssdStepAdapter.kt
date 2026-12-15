package com.meganet.syrex.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.meganet.syrex.R
import com.meganet.syrex.ussd.PerfilPasso

class UssdStepAdapter(
    private val onEditar: (PerfilPasso) -> Unit,
    private val onRemover: (PerfilPasso) -> Unit
) : RecyclerView.Adapter<UssdStepAdapter.ViewHolder>() {

    private var passos: List<PerfilPasso> = emptyList()

    fun submit(lista: List<PerfilPasso>) {
        passos = lista
        notifyDataSetChanged()
    }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvNumero: TextView = view.findViewById(R.id.tvPassoNumero)
        val tvDescricao: TextView = view.findViewById(R.id.tvPassoDescricao)
        val tvValor: TextView = view.findViewById(R.id.tvPassoValor)
        val btnEditar: MaterialButton = view.findViewById(R.id.btnEditarPasso)
        val btnRemover: MaterialButton = view.findViewById(R.id.btnRemoverPasso)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_ussd_step, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val passo = passos[position]
        holder.tvNumero.text = "Passo ${passo.numero}"
        holder.tvDescricao.text = passo.descricao.ifBlank { "(sem descrição)" }
        
        val valorMostrar = when {
            passo.valor.isBlank() && passo.eResultadoFinal -> "[Fim do Fluxo]"
            passo.valor.isBlank() -> "[Só espera]"
            else -> "→ ${passo.valor}"
        }
        holder.tvValor.text = valorMostrar

        holder.btnEditar.setOnClickListener { onEditar(passo) }
        holder.btnRemover.setOnClickListener { onRemover(passo) }
    }

    override fun getItemCount() = passos.size
}
