package com.meganet.syrex.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.meganet.syrex.R
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.products.PackageCatalog
import com.meganet.syrex.products.PackageProduct
import com.meganet.syrex.products.PackageStore
import com.meganet.syrex.util.SyrexLog

/**
 * Ecrã de gestão do catálogo de pacotes (semanal / mensal).
 *
 * Permite ver, adicionar, editar, remover produtos e restaurar o default.
 * Alterações aplicam-se imediatamente no TransferEngine (via PackageCatalog).
 */
class PacotesActivity : AppCompatActivity() {

    private lateinit var store: PackageStore
    private lateinit var rvPacotes: RecyclerView
    private lateinit var tvVazio: TextView
    private lateinit var tabPacotes: TabLayout

    private var tipoAtual: TipoPacote = TipoPacote.SEMANAL
    private val adapter = PacotesAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pacotes)

        PackageCatalog.init(this)
        store = PackageStore(this)

        rvPacotes  = findViewById(R.id.rvPacotes)
        tvVazio    = findViewById(R.id.tvPacotesVazio)
        tabPacotes = findViewById(R.id.tabPacotes)

        rvPacotes.layoutManager = LinearLayoutManager(this)
        rvPacotes.adapter = adapter

        tabPacotes.addTab(tabPacotes.newTab().setText("Semanal"))
        tabPacotes.addTab(tabPacotes.newTab().setText("Mensal"))

        tabPacotes.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                tipoAtual = if (tab.position == 0) TipoPacote.SEMANAL else TipoPacote.MENSAL
                recarregar()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        findViewById<View>(R.id.btnAdicionarPacote).setOnClickListener {
            abrirDialogEdicao(null)
        }

        findViewById<View>(R.id.btnResetPacotes).setOnClickListener {
            confirmarReset()
        }

        recarregar()
    }

    private fun recarregar() {
        val lista = store.lista(tipoAtual)

        // Named parameters — evita ambiguidade de parsing do Kotlin
        // quando se passam duas lambdas dentro dos parênteses.
        adapter.submit(
            novos = lista,
            onEdit = { p -> abrirDialogEdicao(p) },
            onDelete = { p -> confirmarRemocao(p) }
        )

        if (lista.isEmpty()) {
            rvPacotes.visibility = View.GONE
            tvVazio.visibility = View.VISIBLE
            tvVazio.text = "(sem pacotes ${tipoAtual.name.lowercase()})"
        } else {
            rvPacotes.visibility = View.VISIBLE
            tvVazio.visibility = View.GONE
        }
    }

    private fun abrirDialogEdicao(existente: PackageProduct?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_pacote, null)

        val etId         = view.findViewById<EditText>(R.id.dlgPacoteId)
        val etPreco      = view.findViewById<EditText>(R.id.dlgPacotePreco)
        val etMb         = view.findViewById<EditText>(R.id.dlgPacoteMb)
        val etLabel      = view.findViewById<EditText>(R.id.dlgPacoteLabel)
        val etMenu       = view.findViewById<EditText>(R.id.dlgPacoteMenu)
        val etSubmenu    = view.findViewById<EditText>(R.id.dlgPacoteSubmenu)
        val swDisponivel = view.findViewById<MaterialSwitch>(R.id.dlgPacoteDisponivel)
        val tvTitulo     = view.findViewById<TextView>(R.id.dlgTituloPacote)

        val menuPadrao = if (tipoAtual == TipoPacote.SEMANAL) "4" else "5"
        val validadeDias = if (tipoAtual == TipoPacote.SEMANAL) 7 else 30

        if (existente != null) {
            tvTitulo.text = "Editar pacote"
            etId.setText(existente.id)
            etId.isEnabled = false
            etPreco.setText(existente.precoMT.toString())
            etMb.setText(existente.volumeMB.toString())
            etLabel.setText(existente.label)
            etMenu.setText(existente.opcaoMenuPrincipal)
            etSubmenu.setText(existente.opcaoNoSubmenu)
            swDisponivel.isChecked = existente.disponivel
        } else {
            tvTitulo.text = "Novo pacote"
            etMenu.setText(menuPadrao)
            swDisponivel.isChecked = true
        }

        AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("Guardar", null)
            .setNegativeButton("Cancelar", null)
            .create()
            .apply {
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val id      = etId.text?.toString()?.trim()?.uppercase().orEmpty()
                        val preco   = etPreco.text?.toString()?.toIntOrNull()
                        val mb      = etMb.text?.toString()?.toIntOrNull()
                        val label   = etLabel.text?.toString()?.trim().orEmpty()
                        val menu    = etMenu.text?.toString()?.trim().orEmpty()
                        val submenu = etSubmenu.text?.toString()?.trim().orEmpty()

                        when {
                            id.isBlank() -> {
                                Toast.makeText(this@PacotesActivity, "ID vazio", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            preco == null || preco <= 0 -> {
                                Toast.makeText(this@PacotesActivity, "Preço inválido", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            mb == null || mb <= 0 -> {
                                Toast.makeText(this@PacotesActivity, "Volume inválido", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            menu.isBlank() || submenu.isBlank() -> {
                                Toast.makeText(this@PacotesActivity, "Opções USSD obrigatórias", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                        }

                        val novo = PackageProduct(
                            id = id,
                            tipo = tipoAtual,
                            precoMT = preco ?: 0,
                            volumeMB = mb ?: 0,
                            label = label.ifBlank { "$mb MB" },
                            validadeDias = validadeDias,
                            opcaoMenuPrincipal = menu,
                            opcaoNoSubmenu = submenu,
                            disponivel = swDisponivel.isChecked
                        )

                        store.upsert(tipoAtual, novo)
                        SyrexLog.i("PACOTES", "upsert ${novo.id} · ${novo.resumo()}")
                        recarregar()
                        dismiss()
                    }
                }
            }
            .show()
    }

    private fun confirmarRemocao(p: PackageProduct) {
        AlertDialog.Builder(this)
            .setTitle("Remover pacote")
            .setMessage("Remover '${p.id}' (${p.resumo()})?")
            .setPositiveButton("Remover") { _, _ ->
                store.remover(tipoAtual, p.id)
                SyrexLog.i("PACOTES", "remover ${p.id}")
                recarregar()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmarReset() {
        AlertDialog.Builder(this)
            .setTitle("Restaurar padrão")
            .setMessage("Volta a usar o catálogo original do Syrex. As tuas alterações são perdidas.")
            .setPositiveButton("Restaurar") { _, _ ->
                store.resetar()
                SyrexLog.i("PACOTES", "reset → default")
                recarregar()
                Toast.makeText(this, "Catálogo restaurado", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ════════════════════════════════════════════════════════
    // ADAPTER
    // ════════════════════════════════════════════════════════

    private inner class PacotesAdapter : RecyclerView.Adapter<PacotesAdapter.VH>() {

        private val lista = mutableListOf<PackageProduct>()
        private var onEdit: (PackageProduct) -> Unit = {}
        private var onDelete: (PackageProduct) -> Unit = {}

        fun submit(
            novos: List<PackageProduct>,
            onEdit: (PackageProduct) -> Unit,
            onDelete: (PackageProduct) -> Unit
        ) {
            lista.clear()
            lista.addAll(novos)
            this.onEdit = onEdit
            this.onDelete = onDelete
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_pacote_edit, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(lista[position])

        override fun getItemCount(): Int = lista.size

        inner class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val tvTitulo: TextView = itemView.findViewById(R.id.tvItemPacoteTitulo)
            private val tvDetalhe: TextView = itemView.findViewById(R.id.tvItemPacoteDetalhe)
            private val btnEdit: TextView = itemView.findViewById(R.id.btnItemEdit)
            private val btnDelete: TextView = itemView.findViewById(R.id.btnItemDelete)

            fun bind(p: PackageProduct) {
                tvTitulo.text = p.resumo()
                tvDetalhe.text = "id=${p.id} · opção ${p.opcaoMenuPrincipal} → ${p.opcaoNoSubmenu}" +
                    if (!p.disponivel) " · OCULTO" else ""
                btnEdit.setOnClickListener { onEdit(p) }
                btnDelete.setOnClickListener { onDelete(p) }
            }
        }
    }
}
