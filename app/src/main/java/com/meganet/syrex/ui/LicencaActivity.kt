package com.meganet.syrex.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.meganet.syrex.MainActivity
import com.meganet.syrex.R
import com.meganet.syrex.license.LicenseManager
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.GodCode
import kotlinx.coroutines.launch

/**
 * Primeiro acesso: um único campo — o nome da conta no SYNTRA (tenant).
 * O servidor liga o deviceId à conta e devolve a validade real.
 */
class LicencaActivity : AppCompatActivity() {

    private lateinit var settings: SyrexSettings
    private lateinit var licenseManager: LicenseManager

    private lateinit var tvDeviceId: TextView
    private lateinit var btnCopiarDeviceId: MaterialButton
    private lateinit var etTenant: TextInputEditText
    private lateinit var btnActivar: MaterialButton
    private lateinit var progressActivar: ProgressBar
    private lateinit var tvMensagem: TextView
    private lateinit var btnSairSemLicenca: MaterialButton
    private lateinit var btnGodMode: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FLAG_SECURE removido — screenshots permitidos
        setContentView(R.layout.activity_licenca)

        settings = SyrexSettings(this)
        licenseManager = LicenseManager(this, settings)
        findViewById<MaterialButton>(R.id.btnConfigurarLigacao).setOnClickListener { configurarLigacao(settings) }

        bindViews()
        preencherCampos()
        setupListeners()
    }

    private fun bindViews() {
        tvDeviceId           = findViewById(R.id.tvDeviceId)
        btnCopiarDeviceId    = findViewById(R.id.btnCopiarDeviceId)
        etTenant             = findViewById(R.id.etTenant)
        btnActivar           = findViewById(R.id.btnActivar)
        progressActivar      = findViewById(R.id.progressActivar)
        tvMensagem           = findViewById(R.id.tvMensagem)
        btnSairSemLicenca    = findViewById(R.id.btnSairSemLicenca)
        btnGodMode           = findViewById(R.id.btnGodMode)
    }

    private fun preencherCampos() {
        tvDeviceId.text = settings.deviceId
        if (settings.tenantId.isNotBlank()) etTenant.setText(settings.tenantId)
    }

    private fun setupListeners() {
        btnCopiarDeviceId.setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Device ID", settings.deviceId))
            Toast.makeText(this, "Device ID copiado", Toast.LENGTH_SHORT).show()
        }

        btnActivar.setOnClickListener { ligarAPartirDoCampo() }
        // "Done" no teclado liga a conta em vez de deixar o utilizador preso no ecrã.
        etTenant.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
            ) {
                ligarAPartirDoCampo()
                true
            } else false
        }

        btnSairSemLicenca.setOnClickListener {
            abrirMain()
        }

        // Código de administrador em separado — o campo principal é só a conta SYNTRA.
        btnGodMode.setOnClickListener { pedirCodigoAdministrador() }
    }

    private fun pedirCodigoAdministrador() {
        val input = android.widget.EditText(this).apply {
            hint = "Código de administrador"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Modo Deus")
            .setView(input)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Activar") { _, _ ->
                val valor = input.text?.toString()?.trim().orEmpty()
                if (valor.isEmpty()) return@setPositiveButton
                val r = GodCode.verificar(this, valor)
                when (r.motivo) {
                    GodCode.Resultado.Motivo.OK -> {
                        GodCode.activar(this)
                        mostrarDialogoDeus()
                    }
                    GodCode.Resultado.Motivo.BLOQUEADO_RATE_LIMIT ->
                        Toast.makeText(this, GodCode.mensagem(r.motivo), Toast.LENGTH_LONG).show()
                    else ->
                        Toast.makeText(this, GodCode.mensagem(r.motivo), Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun ligarAPartirDoCampo() {
        val conta = etTenant.text?.toString()?.trim().orEmpty()
        if (conta.isEmpty()) {
            mostrarMensagem("Escreve o nome da conta SYNTRA", erro = true)
            return
        }
        // Evita pedidos repetidos enquanto um já está em curso.
        if (!btnActivar.isEnabled) return
        ligarConta(conta)
    }

    override fun onResume() {
        super.onResume()
        // Já vinculado e válido — não prender o utilizador neste ecrã.
        if (settings.tenantId.isNotBlank() && licenseManager.temLicencaValida()) {
            abrirMain()
        }
    }

    private fun ligarConta(conta: String) {
        // Vincular este aparelho à conta SYNTRA
        btnActivar.isEnabled = false
        progressActivar.visibility = View.VISIBLE
        tvMensagem.visibility = View.GONE

        lifecycleScope.launch {
            try {
                val resultado = licenseManager.vincularTenant(conta)

                progressActivar.visibility = View.GONE
                btnActivar.isEnabled = true

                if (resultado.isSuccess) {
                    val motivoBloqueio = licenseManager.motivoBloqueio()
                    val lic = resultado.getOrNull()

                    when {
                        motivoBloqueio == "LICENCA_INATIVA" || motivoBloqueio == "LICENCA_EXPIRADA" -> {
                            // A conta ficou ligada: sai do ecrã e deixa o bloqueio explicar o motivo.
                            mostrarMensagem(
                                "✗ Conta ligada, mas a licença está inativa.\nRenova no SYNTRA para continuar.",
                                erro = true
                            )
                            android.os.Handler(mainLooper).postDelayed({ abrirMain() }, 1200)
                        }
                        lic != null -> {
                            mostrarMensagem(
                                "✓ Aparelho ligado\nConta: ${settings.tenantId}\nExpira: ${lic.licencaAte.ifBlank { "—" }}",
                                erro = false
                            )
                            android.os.Handler(mainLooper).postDelayed({ abrirMain() }, 900)
                        }
                        else -> {
                            mostrarMensagem("✗ Resposta inválida do servidor", erro = true)
                        }
                    }
                } else {
                    val motivo = resultado.exceptionOrNull()?.message ?: "ERRO_DESCONHECIDO"
                    mostrarMensagem("✗ ${traduzirErro(motivo)}", erro = true)
                }

            } catch (e: Exception) {
                // v2.0: try-catch para apanhar ClassCastException ou outros erros
                progressActivar.visibility = View.GONE
                btnActivar.isEnabled = true
                mostrarMensagem("✗ Erro ao ligar conta: ${e.message}", erro = true)
            }
        }
    }

    private fun mostrarDialogoDeus() {
        val view = layoutInflater.inflate(R.layout.dialog_god_mode, null)
        AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .setPositiveButton("Continuar") { _, _ ->
                abrirMain()
            }
            .show()
    }

    private fun traduzirErro(codigo: String): String {
        if (codigo.contains("ParameterizedType")) return "Falha interna na comunicação. Verifica a versão do SYREX."
        if (codigo == "HTTP_401" || codigo == "HTTP_403") return "Acesso recusado. Verifica o token e as permissões."
        if (codigo.startsWith("HTTP_")) {
            return "Servidor indisponível ($codigo). Tenta de novo."
        }
        return when (codigo) {
            "TENANT_VAZIO" -> "Escreve o nome da conta SYNTRA"
            "TENANT_INVALIDO" -> "Nome de conta inválido (letras, números, _ ou -)"
            "TENANT_NAO_ENCONTRADO" -> "Conta não encontrada no SYNTRA"
            "TENANT_OBRIGATORIO" -> "Falta o nome da conta SYNTRA"
            "DEVICE_INVALIDO" -> "Device ID inválido — reinstala a app"
            "SEM_TENANT" -> "Conta SYNTRA não configurada"
            "SEM_URL_BOT" -> "URL do bot não configurado"
            "RESPOSTA_VAZIA" -> "Resposta vazia do bot"
            "TOKEN_VAZIO" -> "Token vazio na resposta"
            "LICENCA_EXPIRADA" -> "Licença expirada. Renova no SYNTRA"
            "CLIENTE_BLOQUEADO" -> "Cliente bloqueado pelo administrador"
            else -> "Erro: $codigo"
        }
    }

    private fun mostrarMensagem(texto: String, erro: Boolean) {
        tvMensagem.text = texto
        tvMensagem.visibility = View.VISIBLE
        tvMensagem.setTextColor(
            if (erro) 0xFFFF5252.toInt() else 0xFF00E5A0.toInt()
        )
    }

    private fun abrirMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
