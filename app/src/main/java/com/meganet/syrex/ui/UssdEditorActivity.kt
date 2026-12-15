package com.meganet.syrex.ui

import android.app.AlertDialog
import android.os.Bundle
import android.content.ContentValues
import android.net.Uri
import android.view.View
import android.widget.ArrayAdapter
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.meganet.syrex.R
import com.meganet.syrex.data.PerfilStore
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.ussd.PerfilPasso
import com.meganet.syrex.ussd.PerfilUssd
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class UssdEditorActivity : AppCompatActivity() {

    private lateinit var store: PerfilStore
    private lateinit var adapter: UssdStepAdapter
    private lateinit var spinner: Spinner
    private lateinit var rvPassos: RecyclerView
    private lateinit var tvInfoPerfil: TextView

    private var perfis: MutableList<PerfilUssd> = mutableListOf()
    private var perfilAtual: PerfilUssd? = null

    // SAF (Storage Access Framework): exportar/importar perfis entre Syrex
    private lateinit var launcherExportar: ActivityResultLauncher<String>
    private lateinit var launcherImportar: ActivityResultLauncher<Array<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FLAG_SECURE removido — screenshots permitidos
setContentView(R.layout.activity_ussd_editor)

        store = PerfilStore(this)
        spinner = findViewById(R.id.spinnerPerfis)
        rvPassos = findViewById(R.id.rvPassos)
        tvInfoPerfil = findViewById(R.id.tvInfoPerfil)

        setupRecycler()
        setupBotoes()
        registerExport()
        registerImport()
        carregarPerfis()
    }

    private fun registerExport() {
        launcherExportar = registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/vnd.meganet.syrex.perfis+json")
        ) { uri ->
            if (uri != null) {
                try {
                    val blob = store.exportarBlob()
                    val out: OutputStream? = contentResolver.openOutputStream(uri)
                    out?.use { it.write(blob.toByteArray(Charsets.UTF_8)) }
                    Toast.makeText(this, "Exportados ${store.todos().size} perfis → ${getNome(uri)}", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "❌ Falha ao exportar: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun registerImport() {
        launcherImportar = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                try {
                    val conteudo = contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { if (it.isEmpty()) null else it } ?: ByteArray(0)
                    val resultado = store.importarBlob(conteudo.toString(Charsets.UTF_8))
                    if (resultado.ok) {
                        carregarPerfis()
                        Toast.makeText(this, "✅ Importados ${resultado.importados} perfis", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, "❌ ${resultado.mensagem}", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "❌ Falha ao importar: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun getNome(uri: Uri): String = uri.path?.substringAfterLast('/') ?: "ficheiro"

    private fun exportarPerfis() {
        launcherExportar.launch("syrex-perfis-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())}.json")
    }

    private fun importarPerfis() {
        launcherImportar.launch(arrayOf("application/json", "*/*"))
    }

    private fun setupRecycler() {
        adapter = UssdStepAdapter(
            onEditar = { passo -> abrirDialogoEditarPasso(passo) },
            onRemover = { passo -> confirmarRemoverPasso(passo) }
        )
        rvPassos.layoutManager = LinearLayoutManager(this)
        rvPassos.adapter = adapter
    }

    private fun setupBotoes() {
        findViewById<MaterialButton>(R.id.btnNovoPerfil).setOnClickListener { criarPerfilNovo() }
        findViewById<MaterialButton>(R.id.btnEditarPerfil).setOnClickListener {
            perfilAtual?.let { abrirDialogoEditarPerfil(it) }
        }
        findViewById<MaterialButton>(R.id.btnHistorico).setOnClickListener { abrirHistorico() }
        findViewById<MaterialButton>(R.id.btnAdicionarPasso).setOnClickListener { adicionarPasso() }
        findViewById<MaterialButton>(R.id.btnGuardarPerfil).setOnClickListener { guardarPerfilAtual() }
        findViewById<MaterialButton>(R.id.btnRestaurarPadrao).setOnClickListener { restaurarPadrao() }
        findViewById<MaterialButton>(R.id.btnExportar).setOnClickListener { exportarPerfis() }
        findViewById<MaterialButton>(R.id.btnImportar).setOnClickListener { importarPerfis() }
        findViewById<MaterialButton>(R.id.btnPublicar).setOnClickListener { publicarPerfilAtual() }
    }

    private fun carregarPerfis() {
        perfis = store.todos().sortedBy { it.tipoPacote.ordinal }.toMutableList()
        if (perfis.isEmpty()) {
            Toast.makeText(this, "Nenhum perfil. Cria um novo.", Toast.LENGTH_SHORT).show()
            return
        }

        val nomes = perfis.map { "${it.nome} [v${it.versao} ${it.estado.name}]" }
        val adapterSpinner = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, nomes)
        spinner.adapter = adapterSpinner

        spinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in perfis.indices) {
                    perfilAtual = perfis[position]
                    atualizarUI()
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        })
    }

    private fun atualizarUI() {
        val perfil = perfilAtual ?: return
        adapter.submit(perfil.passos)
        tvInfoPerfil.text = "Operadora: ${perfil.operadora} | Código: ${perfil.codigoInicial} | " +
            "v${perfil.versao} ${perfil.estado.name} | " +
            "Sucesso(${perfil.mensagensSucesso.size}) Erro(${perfil.mensagensErro.size})"
    }

    private fun criarPerfilNovo() {
        val novoId = "custom_${System.currentTimeMillis()}"
        val novo = PerfilUssd(
            id = novoId,
            nome = "Novo Perfil",
            operadora = "Vodacom",
            codigoInicial = "*162#",
            tipoPacote = TipoPacote.DIARIO,
            passos = emptyList(),
            mensagensSucesso = emptyList(),
            mensagensErro = emptyList(),
            estado = PerfilUssd.Estado.RASCUNHO
        )
        store.guardar(novo)
        perfis.add(novo)
        carregarPerfis()
        spinner.setSelection(perfis.indexOfFirst { it.id == novoId })
        Toast.makeText(this, "Perfil criado. Edita os dados e adiciona passos.", Toast.LENGTH_LONG).show()
    }

    private fun abrirDialogoEditarPerfil(perfil: PerfilUssd) {
        val view = layoutInflater.inflate(R.layout.dialog_editar_perfil, null)
        val etNome = view.findViewById<EditText>(R.id.etNome)
        val etOperadora = view.findViewById<EditText>(R.id.etOperadora)
        val etCodigo = view.findViewById<EditText>(R.id.etCodigo)
        val etTipo = view.findViewById<EditText>(R.id.etTipoPacote)
        val spinnerEstado = view.findViewById<Spinner>(R.id.spinnerEstado)
        val etSucesso = view.findViewById<EditText>(R.id.etMensagensSucesso)
        val etErro = view.findViewById<EditText>(R.id.etMensagensErro)

        etNome.setText(perfil.nome)
        etOperadora.setText(perfil.operadora)
        etCodigo.setText(perfil.codigoInicial)
        etTipo.setText(perfil.tipoPacote.name)
        etSucesso.setText(perfil.mensagensSucesso.joinToString("\n"))
        etErro.setText(perfil.mensagensErro.joinToString("\n"))

        val estados = PerfilUssd.Estado.values().map { it.name }
        spinnerEstado.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, estados)
        spinnerEstado.setSelection(perfil.estado.ordinal)

        AlertDialog.Builder(this)
            .setTitle("Editar Dados do Perfil")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                val tipoNovo = try { TipoPacote.valueOf(etTipo.text.toString().trim().uppercase()) } catch (_: Exception) { perfil.tipoPacote }
                val perfilAtualizado = perfil.copy(
                    nome = etNome.text.toString().trim().ifBlank { "Sem nome" },
                    operadora = etOperadora.text.toString().trim(),
                    codigoInicial = etCodigo.text.toString().trim().ifBlank { "*162#" },
                    tipoPacote = tipoNovo,
                    estado = PerfilUssd.Estado.valueOf(spinnerEstado.selectedItem.toString()),
                    mensagensSucesso = etSucesso.text.toString().split("\n").map { it.trim() }.filter { it.isNotBlank() },
                    mensagensErro = etErro.text.toString().split("\n").map { it.trim() }.filter { it.isNotBlank() }
                )
                store.guardar(perfilAtualizado)
                perfilAtual = perfilAtualizado
                perfis = perfis.map { if (it.id == perfilAtualizado.id) perfilAtualizado else it }.toMutableList()
                atualizarUI()
                Toast.makeText(this, "Dados do perfil guardados", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun abrirDialogoEditarPasso(passo: PerfilPasso) {
        val view = layoutInflater.inflate(R.layout.dialog_editar_passo, null)
        val etDesc = view.findViewById<EditText>(R.id.etDescricao)
        val etValor = view.findViewById<EditText>(R.id.etValor)
        val etTextos = view.findViewById<EditText>(R.id.etTextosEsperados)
        val cbColar = view.findViewById<CheckBox>(R.id.cbColar)
        val cbFinal = view.findViewById<CheckBox>(R.id.cbResultadoFinal)

        etDesc.setText(passo.descricao)
        etValor.setText(passo.valor)
        etTextos.setText(passo.textosEsperados.joinToString("\n"))
        cbColar.isChecked = passo.colar
        cbFinal.isChecked = passo.eResultadoFinal

        AlertDialog.Builder(this)
            .setTitle("Editar Passo ${passo.numero}")
            .setView(view)
            .setPositiveButton("Guardar") { _, _ ->
                val novoPasso = passo.copy(
                    descricao = etDesc.text.toString().trim(),
                    valor = etValor.text.toString().trim(),
                    textosEsperados = etTextos.text.toString().split("\n").map { it.trim() }.filter { it.isNotBlank() },
                    colar = cbColar.isChecked,
                    eResultadoFinal = cbFinal.isChecked
                )
                salvarPasso(novoPasso)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun salvarPasso(passo: PerfilPasso) {
        val perfil = perfilAtual ?: return
        val novosPassos = perfil.passos.map { if (it.numero == passo.numero) passo else it }
        perfilAtual = perfil.copy(passos = novosPassos)
        val perfilParaGuardar = perfilAtual
        if (perfilParaGuardar == null) {
            Toast.makeText(this, "Perfil inválido", Toast.LENGTH_SHORT).show()
        } else {
            store.guardar(perfilParaGuardar)
        }
        adapter.submit(novosPassos)
        Toast.makeText(this, "Passo ${passo.numero} guardado", Toast.LENGTH_SHORT).show()
    }

    private fun confirmarRemoverPasso(passo: PerfilPasso) {
        AlertDialog.Builder(this)
            .setTitle("Remover Passo ${passo.numero}?")
            .setMessage(passo.descricao)
            .setPositiveButton("Remover") { _, _ ->
                val perfil = perfilAtual ?: return@setPositiveButton
                val novosPassos = perfil.passos.filterNot { it.numero == passo.numero }
                val reenumerados = novosPassos.mapIndexed { idx, p -> p.copy(numero = idx + 1) }
                perfilAtual = perfil.copy(passos = reenumerados)
                val perfilParaGuardar = perfilAtual
        if (perfilParaGuardar == null) {
            Toast.makeText(this, "Perfil inválido", Toast.LENGTH_SHORT).show()
        } else {
            store.guardar(perfilParaGuardar)
        }
                adapter.submit(reenumerados)
                Toast.makeText(this, "Passo removido", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun adicionarPasso() {
        val perfil = perfilAtual ?: run {
            Toast.makeText(this, "Cria um perfil primeiro", Toast.LENGTH_SHORT).show()
            return
        }
        val proximoNumero = (perfil.passos.maxOfOrNull { it.numero } ?: 0) + 1
        val novoPasso = PerfilPasso(
            numero = proximoNumero,
            valor = "",
            textosEsperados = listOf(""),
            descricao = "Novo passo",
            colar = true,
            eResultadoFinal = false
        )
        val novosPassos = perfil.passos + novoPasso
        perfilAtual = perfil.copy(passos = novosPassos)
        val perfilParaGuardar = perfilAtual
        if (perfilParaGuardar == null) {
            Toast.makeText(this, "Perfil inválido", Toast.LENGTH_SHORT).show()
        } else {
            store.guardar(perfilParaGuardar)
        }
        adapter.submit(novosPassos)
        abrirDialogoEditarPasso(novoPasso)
    }

    private fun guardarPerfilAtual() {
        val perfil = perfilAtual ?: return
        store.guardar(perfil)
        Toast.makeText(this, "Perfil '${perfil.nome}' guardado (${perfil.passos.size} passos)", Toast.LENGTH_SHORT).show()
    }

    // ──────────── PUBLICAR ────────────
    private fun publicarPerfilAtual() {
        val perfil = perfilAtual ?: run {
            Toast.makeText(this, "Seleciona um perfil primeiro", Toast.LENGTH_SHORT).show()
            return
        }

        val resultado = store.publicar(perfil)

        if (resultado.ok && resultado.perfilPublicado != null) {
            perfilAtual = resultado.perfilPublicado
            perfis = perfis.map { if (it.id == resultado.perfilPublicado.id) resultado.perfilPublicado else it }.toMutableList()
            carregarPerfis()
            atualizarUI()
            Toast.makeText(this, "✅ Publicado v${resultado.perfilPublicado.versao}", Toast.LENGTH_LONG).show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("❌ Não é possível publicar")
                .setMessage(resultado.erro.replace(" • ", "\n\n"))
                .setPositiveButton("Corrigir", null)
                .show()
        }
    }

    // ──────────── HISTÓRICO ────────────
    private fun abrirHistorico() {
        val perfil = perfilAtual ?: return
        val versoes = store.listarVersoes(perfil.id)

        if (versoes.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Histórico de ${perfil.nome}")
                .setMessage("Este perfil ainda não tem versões publicadas.\n\nA primeira publicação cria a v1.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val nomes = versoes.map { v ->
            val data = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(v.publicadoEm))
            "v${v.versao} — $data — ${v.passos.size} passos"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Histórico de ${perfil.nome}")
            .setItems(nomes) { _, index ->
                val versao = versoes[index]
                confirmarRollback(perfil, versao.versao)
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun confirmarRollback(perfil: PerfilUssd, versaoAlvo: Int) {
        AlertDialog.Builder(this)
            .setTitle("Reverter para v$versaoAlvo?")
            .setMessage("Os dados da v$versaoAlvo serão restaurados e publicados como uma nova versão (v${perfil.versao + 1}). O histórico atual mantém-se.")
            .setPositiveButton("Reverter") { _, _ ->
                val resultado = store.rollback(perfil.id, versaoAlvo)
                if (resultado != null) {
                    perfilAtual = resultado
                    perfis = perfis.map { if (it.id == resultado.id) resultado else it }.toMutableList()
                    carregarPerfis()
                    atualizarUI()
                    Toast.makeText(this, "✅ Revertido de v$versaoAlvo (nova v${resultado.versao})", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Falha no rollback — versão não encontrada", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun restaurarPadrao() {
        AlertDialog.Builder(this)
            .setTitle("Restaurar Padrões")
            .setMessage("Isto apaga TODOS os perfis (incluindo os personalizados) e recria os 3 originais. Continuar?")
            .setPositiveButton("Restaurar") { _, _ ->
                store.apagarTudoERecriar()
                carregarPerfis()
                Toast.makeText(this, "Padrões restaurados", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
