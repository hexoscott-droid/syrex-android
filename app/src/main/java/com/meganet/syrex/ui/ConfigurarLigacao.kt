package com.meganet.syrex.ui

import android.text.InputType
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.meganet.syrex.api.ApiClient
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.GodCode
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Autorizar apenas esta edição, sem activar privilégios nem alterar a licença.
internal fun AppCompatActivity.configurarLigacao(settings: SyrexSettings) {
    val codigo = campoSecreto("Código de administrador")
    AlertDialog.Builder(this).setTitle("Configurar ligação").setView(codigo)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Continuar") { _, _ ->
            val resultado = GodCode.verificar(this, codigo.text.toString())
            if (resultado.motivo == GodCode.Resultado.Motivo.OK) editarLigacao(settings)
            else Toast.makeText(this, GodCode.mensagem(resultado.motivo), Toast.LENGTH_LONG).show()
        }.create().mostrarSeguro()
}

private fun AppCompatActivity.campoSecreto(rotulo: String) = EditText(this).apply {
    hint = rotulo
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    isSaveEnabled = false
}

private fun AlertDialog.mostrarSeguro() {
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    show()
}

private fun AppCompatActivity.editarLigacao(settings: SyrexSettings) {
    val dominio = EditText(this).apply {
        hint = "Domínio HTTPS"
        setSingleLine()
        setText(settings.botUrl.ifBlank { SyrexSettings.DOMINIO_OFICIAL })
    }
    val token = campoSecreto("Novo token (vazio mantém o actual)")
    val estado = TextView(this)
    val campos = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val margem = (20 * resources.displayMetrics.density).toInt()
        setPadding(margem, margem, margem, margem)
        addView(dominio)
        addView(Button(context).apply {
            text = "Usar domínio oficial"
            setOnClickListener { dominio.setText(SyrexSettings.DOMINIO_OFICIAL) }
        })
        addView(token)
        addView(estado)
    }
    val dialog = AlertDialog.Builder(this).setTitle("Ligação ao bot")
        .setView(ScrollView(this).apply { addView(campos) })
        .setNegativeButton("Cancelar", null).setNeutralButton("Testar", null)
        .setPositiveButton("Guardar", null).create()
    dialog.mostrarSeguro()
    fun executar(guardar: Boolean) {
        val url = dominio.text.toString().trim().toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null || url.encodedPath != "/") {
            estado.text = "Usa um domínio HTTPS sem caminho ou credenciais."
            return
        }
        val mudou = url != settings.botUrl.toHttpUrlOrNull()
        val novo = token.text.toString().trim()
        if (mudou && novo.isEmpty()) {
            estado.text = "Para mudar de servidor, introduz o token desse servidor."
            return
        }
        val chave = novo.ifBlank { settings.tokenEfetivo() }
        if (chave.isBlank() || chave.any { it.code !in 33..126 }) {
            estado.text = "Introduz o token sem espaços nem prefixo Bearer."
            return
        }
        if (guardar) {
            settings.guardarLigacao(url.toString().removeSuffix("/"), novo, mudou)
            dialog.dismiss()
            Toast.makeText(this, "Ligação guardada. Volta a verificar a licença.", Toast.LENGTH_LONG).show()
            return
        }
        val testar = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        testar.isEnabled = false
        estado.text = "A testar ligação…"
        lifecycleScope.launch {
            val mensagem = try {
                val resp = ApiClient.get(url.toString()).vinculo(settings.deviceId, "Bearer $chave")
                when (resp.code()) {
                    401, 403 -> "Acesso recusado. Verifica o token e as permissões."
                    in 200..299 -> "Bot acessível. HTTP ${resp.code()}."
                    else -> "Servidor respondeu HTTP ${resp.code()}."
                }
            } catch (_: java.io.IOException) {
                "Verifica a internet, o domínio e o certificado HTTPS."
            } catch (_: RuntimeException) {
                "Falha interna ao consultar o bot."
            }
            testar.isEnabled = true
            estado.text = mensagem
        }
    }
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { executar(false) }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { executar(true) }
}
