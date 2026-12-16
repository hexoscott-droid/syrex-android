package com.meganet.syrex.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.meganet.syrex.MainActivity
import com.meganet.syrex.R
import com.meganet.syrex.license.LicenseManager
import com.meganet.syrex.settings.SyrexSettings
import kotlinx.coroutines.launch

/**
 * Ecrã de bloqueio por licença expirada/inativa.
 *
 * Só aparece quando [LicenseManager.motivoBloqueio] devolve um motivo:
 *  - o servidor confirmou `active: false`; ou
 *  - a data local (`licenca_ate`) já passou.
 *
 * Nunca aparece por falha de rede. Não fecha a app à força: fica à espera
 * de "Verificar novamente" (renovação no SYNTRA).
 */
class LicencaBloqueadaActivity : AppCompatActivity() {

    companion object {
        @Volatile
        var isAtivo: Boolean = false
            private set
    }

    private lateinit var settings: SyrexSettings
    private lateinit var licenseManager: LicenseManager

    private lateinit var tvMensagem: TextView
    private lateinit var tvDetalhe: TextView
    private lateinit var btnVerificar: MaterialButton
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isAtivo = true
        setContentView(R.layout.activity_licenca_bloqueada)

        settings = SyrexSettings(this)
        licenseManager = LicenseManager(this, settings)
        findViewById<MaterialButton>(R.id.btnConfigurarLigacao).setOnClickListener { configurarLigacao(settings) }

        tvMensagem = findViewById(R.id.tvBloqueioMensagem)
        tvDetalhe = findViewById(R.id.tvBloqueioDetalhe)
        btnVerificar = findViewById(R.id.btnVerificarNovamente)
        progress = findViewById(R.id.progressVerificar)

        // O botão "voltar" não fecha o bloqueio (a app continua viva).
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* mantém o ecrã */ }
        })

        btnVerificar.setOnClickListener { verificar() }
        actualizarTexto()
        verificar()
    }

    override fun onDestroy() {
        isAtivo = false
        super.onDestroy()
    }

    private fun actualizarTexto() {
        val motivo = licenseManager.motivoBloqueio()
        val motivoServidor = settings.licencaMotivoServidor
        tvMensagem.text = when {
            motivoServidor == "LICENCA_SUSPENSA" -> "Conta suspensa pelo administrador. Contacta o suporte."
            motivo == "LICENCA_INATIVA" -> "Licença inativa. Renova no SYNTRA para continuar."
            else -> "Licença expirada. Renova no SYNTRA para continuar."
        }

        val partes = mutableListOf<String>()
        if (settings.tenantId.isNotBlank()) partes += "Conta: ${settings.tenantId}"
        if (settings.clienteId.isNotBlank()) partes += "Cliente: ${settings.clienteId}"
        if (settings.licencaAte.isNotBlank()) partes += "Válida até: ${settings.licencaAte}"
        if (motivoServidor == "LICENCA_SUSPENSA") partes += "O servidor confirmou a suspensão."
        else if (motivo == "LICENCA_INATIVA") partes += "O servidor confirmou que está inativa."

        tvDetalhe.text = partes.joinToString(" · ")
        tvDetalhe.visibility = if (partes.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun verificar() {
        btnVerificar.isEnabled = false
        progress.visibility = View.VISIBLE

        lifecycleScope.launch {
            val resultado = licenseManager.sincronizarEstado(forcar = true)
            progress.visibility = View.GONE
            btnVerificar.isEnabled = true

            if (licenseManager.motivoBloqueio() == null) {
                Toast.makeText(this@LicencaBloqueadaActivity, "Licença ativa ✓", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(this@LicencaBloqueadaActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                )
                finish()
                return@launch
            }

            actualizarTexto()

            val erro = resultado.exceptionOrNull()?.message ?: ""
            val semServidor = erro.startsWith("HTTP_") ||
                erro == "SEM_TENANT" ||
                erro == "SEM_URL_BOT" ||
                erro == "RESPOSTA_VAZIA"

            Toast.makeText(
                this@LicencaBloqueadaActivity,
                if (semServidor) "Sem resposta do servidor. Tenta novamente." else "Ainda bloqueado. Renova no SYNTRA.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
