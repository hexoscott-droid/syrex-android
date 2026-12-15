package com.meganet.syrex.ui

import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.gson.JsonObject
import com.meganet.syrex.R
import com.meganet.syrex.api.ApiClient
import com.meganet.syrex.model.Vinculo
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.DeviceId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ecrã de emparelhamento Syrex (device ↔ grupo / fila).
 *
 * Fluxo:
 *  1) Ao abrir → GET /api/syrex/vinculo  → mostra estado actual
 *  2) Utilizador cola código GRP-… / FILA-… → POST /api/syrex/emparelhar
 *  3) Botão Desemparelhar → POST /api/syrex/desemparelhar
 *
 * Grava o resultado em [SyrexSettings] (vinculoAtivo, vinculoTipo, vinculoAlvo).
 * Não mexe em WS nem em USSD.
 */
class PairingActivity : AppCompatActivity() {

    private lateinit var settings: SyrexSettings

    private lateinit var txtEstado: TextView
    private lateinit var inputCodigo: TextInputEditText
    private lateinit var btnLigar: MaterialButton
    private lateinit var btnDesemparelhar: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pairing)

        settings = SyrexSettings(this)
        // Garante que device_id / android_id existem antes de falar com o bot
        DeviceId.ensure(this, settings)

        txtEstado = findViewById(R.id.txtEstadoVinculo)
        inputCodigo = findViewById(R.id.inputCodigo)
        btnLigar = findViewById(R.id.btnLigar)
        btnDesemparelhar = findViewById(R.id.btnDesemparelhar)

        btnLigar.setOnClickListener {
            val codigo = inputCodigo.text?.toString()?.trim().orEmpty()
            if (codigo.isEmpty()) {
                toast("Cola o código primeiro")
                return@setOnClickListener
            }
            ligar(codigo)
        }

        btnDesemparelhar.setOnClickListener { desemparelhar() }

        // Estado local imediato (feedback rápido antes da rede responder)
        renderEstadoLocal()

        // Depois confirma com o servidor
        consultarEstado()
    }

    // ─────────────────────────────────────────
    // CONSULTAR ESTADO ACTUAL (GET /vinculo)
    // ─────────────────────────────────────────
    private fun consultarEstado() {
        lifecycleScope.launch {
            setBusy(true)
            txtEstado.text = "A consultar…"
            try {
                val api = ApiClient.get(settings.botUrl)
                val deviceId = DeviceId.atual(settings)
                val resp = withContext(Dispatchers.IO) { api.vinculo(deviceId, "Bearer " + settings.tokenEfetivo()) }
                val json = resp.body()

                if (resp.isSuccessful && json != null) {
                    val v = Vinculo.deJson(json)
                    settings.actualizarVinculo(
                        ativo = v.allowed,
                        tipo = v.tipo,
                        alvo = v.alvo,
                        ligadoEm = v.ligadoEm
                    )
                    txtEstado.text = v.descricaoLonga()
                } else {
                    txtEstado.text =
                        "⚠️ Falha ao consultar (HTTP ${resp.code()})\n" +
                        "A mostrar último estado conhecido."
                    renderEstadoLocal()
                }
            } catch (e: Exception) {
                txtEstado.text =
                    "⚠️ Erro de rede: ${e.message}\n" +
                    "A mostrar último estado conhecido."
                renderEstadoLocal()
            } finally {
                setBusy(false)
            }
        }
    }

    // ─────────────────────────────────────────
    // LIGAR (POST /emparelhar)
    // ─────────────────────────────────────────
    private fun ligar(codigo: String) {
        lifecycleScope.launch {
            setBusy(true)
            try {
                val api = ApiClient.get(settings.botUrl)
                val deviceId = DeviceId.atual(settings)
                val body = JsonObject().apply {
                    addProperty("token", settings.tokenEfetivo())
                    addProperty("device_id", deviceId)
                    addProperty("codigo", codigo)
                }
                val resp = withContext(Dispatchers.IO) { api.emparelhar(body) }
                val json = resp.body()

                if (resp.isSuccessful && json?.get("ok")?.asBoolean == true) {
                    val v = Vinculo.deEmparelhamento(json)
                    settings.actualizarVinculo(
                        ativo = true,
                        tipo = v.tipo,
                        alvo = v.alvo,
                        ligadoEm = null
                    )
                    toast("✅ Ligado a ${v.resumo()}")
                    inputCodigo.text?.clear()
                    // Confirma com o servidor (para obter o ligadoEm real)
                    consultarEstado()
                } else {
                    val err = json?.get("error")?.asString
                        ?: "HTTP ${resp.code()}"
                    toast("❌ $err")
                    txtEstado.text = "❌ Falhou: $err"
                }
            } catch (e: Exception) {
                toast("Erro: ${e.message}")
                txtEstado.text = "❌ Erro: ${e.message}"
            } finally {
                setBusy(false)
            }
        }
    }

    // ─────────────────────────────────────────
    // DESEMPARELHAR (POST /desemparelhar)
    // ─────────────────────────────────────────
    private fun desemparelhar() {
        lifecycleScope.launch {
            setBusy(true)
            try {
                val api = ApiClient.get(settings.botUrl)
                val deviceId = DeviceId.atual(settings)
                val body = JsonObject().apply {
                    addProperty("token", settings.tokenEfetivo())
                    addProperty("device_id", deviceId)
                }
                val resp = withContext(Dispatchers.IO) { api.desemparelhar(body) }
                val json = resp.body()

                if (resp.isSuccessful && json?.get("ok")?.asBoolean == true) {
                    settings.limparVinculo()
                    toast("🔓 Desemparelhado")
                    renderEstadoLocal()
                } else {
                    val err = json?.get("error")?.asString
                        ?: "HTTP ${resp.code()}"
                    toast("❌ $err")
                }
            } catch (e: Exception) {
                toast("Erro: ${e.message}")
            } finally {
                setBusy(false)
            }
        }
    }

    // ─────────────────────────────────────────
    // RENDER LOCAL (sem rede)
    // ─────────────────────────────────────────
    private fun renderEstadoLocal() {
        if (settings.vinculoAtivo) {
            txtEstado.text = buildString {
                append("✅ Ligado (guardado)\n")
                append("Tipo: ${settings.vinculoTipo.ifBlank { "-" }}\n")
                append("Alvo: ${settings.vinculoAlvo.ifBlank { "-" }}")
                if (settings.vinculoLigadoEm.isNotBlank()) {
                    append("\nDesde: ${settings.vinculoLigadoEm}")
                }
            }
        } else {
            txtEstado.text =
                "🚫 Sem vínculo\n\nCola o código abaixo e toca em Ligar."
        }
    }

    // ─────────────────────────────────────────
    // UI STATE
    // ─────────────────────────────────────────
    private fun setBusy(busy: Boolean) {
        btnLigar.isEnabled = !busy
        btnDesemparelhar.isEnabled = !busy
        inputCodigo.isEnabled = !busy
        // Opcional: mostrar um ProgressBar se quiseres — nenhum no layout actual
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
