package com.meganet.syrex.ui

import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.meganet.syrex.R
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.license.LicenseManager
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.update.AppUpdater
import com.meganet.syrex.ussd.UssdPassosPadrao
import com.meganet.syrex.util.AppInfo
import com.meganet.syrex.util.BackupManager
import com.meganet.syrex.util.PermissionsHelper
import com.meganet.syrex.util.SyrexLog
import com.meganet.syrex.voice.TtsManager
import com.meganet.syrex.voice.VoiceEvent

class SettingsActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "SyrexSettings"
        private const val URL_PADRAO = "http://145.239.65.118:20258/"
        // v2.0: Removido TOKEN_PADRAO ("Shanila") por questões de segurança.
    }

    private lateinit var settings: SyrexSettings
    private lateinit var tts: TtsManager
    private lateinit var licenseManager: LicenseManager

    // SERVIDOR
    private lateinit var etBotUrl: TextInputEditText
    private lateinit var etToken: TextInputEditText

    // ENTREGA
    private var spinnerModoEntrega: Spinner? = null

    // LIMITES
    private lateinit var etLimiteSim1: TextInputEditText
    private lateinit var etLimiteSim2: TextInputEditText

    // POLL
    private lateinit var etPollIntervalo: TextInputEditText

    // AGENDAMENTO
    private lateinit var switchAgendamento: MaterialSwitch
    private lateinit var tvHoraLigar: TextView
    private lateinit var tvHoraDesligar: TextView

    // VOZ
    private lateinit var switchVozAtiva: MaterialSwitch
    private lateinit var etVozIdioma: TextInputEditText
    private lateinit var etVozVelocidade: TextInputEditText
    private lateinit var btnTestarVoz: MaterialButton

    // v2.0: Keep Awake
    private lateinit var switchKeepAwake: MaterialSwitch
    private lateinit var switchKeepAwakeSoCorrente: MaterialSwitch

    // TEXTO USSD
    private lateinit var etUssdRetries: TextInputEditText
    private lateinit var etUssdTimeout: TextInputEditText
    private lateinit var etUssdTexto1: TextInputEditText
    private lateinit var etUssdTexto2: TextInputEditText
    private lateinit var etUssdTexto3: TextInputEditText
    private lateinit var etUssdTexto4: TextInputEditText
    private lateinit var etUssdTexto5: TextInputEditText
    private lateinit var btnRestaurarUssdPadrao: MaterialButton

    // SEGURANÇA
    private lateinit var etPinReset: TextInputEditText

    // LICENÇA
    private lateinit var tvLicencaEstado: TextView
    private lateinit var tvLicencaCliente: TextView
    private lateinit var tvLicencaExpira: TextView
    private lateinit var btnRenovarLicenca: MaterialButton

    // MANUTENÇÃO
    private lateinit var btnResetContadores: MaterialButton
    private lateinit var btnLimparLogs: MaterialButton

    // PERMISSÕES
    private lateinit var tvEstadoTelefone: TextView
    private lateinit var tvEstadoSms: TextView
    private lateinit var tvEstadoNotificacoes: TextView
    private lateinit var tvEstadoAcessibilidade: TextView
    private lateinit var tvEstadoOverlay: TextView
    private lateinit var btnAbrirAcessibilidade: MaterialButton
    private lateinit var btnAbrirBateria: MaterialButton
    private lateinit var btnAbrirPermissoes: MaterialButton
    private lateinit var btnVerificarPermissoes: MaterialButton

    // SOBRE
    private lateinit var tvSobreVersao: TextView
    private lateinit var tvSobreModelo: TextView
    private lateinit var tvSobreDeviceId: TextView
    private lateinit var tvSobreAutor: TextView
    private lateinit var btnCopiarDeviceId: MaterialButton

    // ALERTAS
    private lateinit var switchAlertas: MaterialSwitch

    // BACKUP
    private lateinit var btnExportarBackup: MaterialButton
    private lateinit var btnImportarBackup: MaterialButton

    // GUARDAR
    private lateinit var btnGuardar: MaterialButton

    private var horaLigarTemp: String = "06:30"
    private var horaDesligarTemp: String = "22:00"

    private val exportarBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(BackupManager.exportar(this).toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(this, "Backup exportado ✓", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Log.w(TAG, "exportar backup: ${e.message}")
            Toast.makeText(this, "Falha ao exportar backup", Toast.LENGTH_LONG).show()
        }
    }

    private val importarBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val texto = contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val res = BackupManager.importar(this, texto)
            Toast.makeText(this, res.mensagem, Toast.LENGTH_LONG).show()
            if (res.ok) {
                settings = SyrexSettings(this)
                carregarValores()
                tts.recarregarConfiguracoes()
                try {
                    val c = ContadorStore(settings)
                    val p = com.meganet.syrex.data.PedidoStore(this)
                    val f = com.meganet.syrex.data.FilaLocalStore(this)
                    com.meganet.syrex.util.Heartbeat.enviarAgora(this, settings, c, p, f, "saldo")
                } catch (e: Exception) {
                    Log.w(TAG, "heartbeat (importar backup): " + e.message)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "importar backup: ${e.message}")
            Toast.makeText(this, "Falha ao ler o backup", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FLAG_SECURE removido — utilizadores podem tirar screenshot para reportar erros
setContentView(R.layout.activity_settings)
        Log.d(TAG, "onCreate")

        settings = SyrexSettings(this)
        tts = TtsManager.get(this, settings)
        licenseManager = LicenseManager(this, settings)

        SyrexLog.init(applicationContext)
        SyrexLog.i("SETTINGS", "onCreate — a abrir ecrã")

        bindViews()
        setupSpinnerEntrega()
        carregarValores()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        actualizarEstadoPermissoes()
        actualizarLicencaUI()
    }

    private fun bindViews() {
        etBotUrl = findViewById(R.id.etBotUrl)
        etToken = findViewById(R.id.etToken)

        spinnerModoEntrega = try {
            findViewById(R.id.spinnerModoEntrega)
        } catch (_: Exception) {
            SyrexLog.w("SETTINGS", "spinnerModoEntrega não encontrado")
            null
        }

        etLimiteSim1 = findViewById(R.id.etLimiteSim1)
        etLimiteSim2 = findViewById(R.id.etLimiteSim2)
        etPollIntervalo = findViewById(R.id.etPollIntervalo)
        switchAgendamento = findViewById(R.id.switchAgendamento)
        tvHoraLigar = findViewById(R.id.tvHoraLigar)
        tvHoraDesligar = findViewById(R.id.tvHoraDesligar)
        switchVozAtiva = findViewById(R.id.switchVozAtiva)
        etVozIdioma = findViewById(R.id.etVozIdioma)
        etVozVelocidade = findViewById(R.id.etVozVelocidade)
        btnTestarVoz = findViewById(R.id.btnTestarVoz)
        switchKeepAwake = findViewById(R.id.switchKeepAwake)
        switchKeepAwakeSoCorrente = findViewById(R.id.switchKeepAwakeSoCorrente)
        etUssdRetries = findViewById(R.id.etUssdRetries)
        etUssdTimeout = findViewById(R.id.etUssdTimeout)
        etUssdTexto1 = findViewById(R.id.etUssdTexto1)
        etUssdTexto2 = findViewById(R.id.etUssdTexto2)
        etUssdTexto3 = findViewById(R.id.etUssdTexto3)
        etUssdTexto4 = findViewById(R.id.etUssdTexto4)
        etUssdTexto5 = findViewById(R.id.etUssdTexto5)
        btnRestaurarUssdPadrao = findViewById(R.id.btnRestaurarUssdPadrao)
        etPinReset = findViewById(R.id.etPinReset)
        tvLicencaEstado = findViewById(R.id.tvLicencaEstado)
        tvLicencaCliente = findViewById(R.id.tvLicencaCliente)
        tvLicencaExpira = findViewById(R.id.tvLicencaExpira)
        btnRenovarLicenca = findViewById(R.id.btnRenovarLicenca)
        btnResetContadores = findViewById(R.id.btnResetContadores)
        findViewById<MaterialButton>(R.id.btnResetSim1).setOnClickListener { resetarSim("1") }
        findViewById<MaterialButton>(R.id.btnResetSim2).setOnClickListener { resetarSim("2") }
        btnLimparLogs = findViewById(R.id.btnLimparLogs)
        tvEstadoTelefone = findViewById(R.id.tvEstadoTelefone)
        tvEstadoSms = findViewById(R.id.tvEstadoSms)
        tvEstadoNotificacoes = findViewById(R.id.tvEstadoNotificacoes)
        tvEstadoAcessibilidade = findViewById(R.id.tvEstadoAcessibilidade)
        tvEstadoOverlay = findViewById(R.id.tvEstadoOverlay)
        btnAbrirAcessibilidade = findViewById(R.id.btnAbrirAcessibilidade)
        btnAbrirBateria = findViewById(R.id.btnAbrirBateria)
        btnAbrirPermissoes = findViewById(R.id.btnAbrirPermissoes)
        btnVerificarPermissoes = findViewById(R.id.btnVerificarPermissoes)
        tvSobreVersao = findViewById(R.id.tvSobreVersao)
        tvSobreModelo = findViewById(R.id.tvSobreModelo)
        tvSobreDeviceId = findViewById(R.id.tvSobreDeviceId)
        tvSobreAutor = findViewById(R.id.tvSobreAutor)
        btnCopiarDeviceId = findViewById(R.id.btnCopiarDeviceId)
        switchAlertas = findViewById(R.id.switchAlertas)
        btnExportarBackup = findViewById(R.id.btnExportarBackup)
        btnImportarBackup = findViewById(R.id.btnImportarBackup)
        btnGuardar = findViewById(R.id.btnGuardar)
    }

    /** Reseta só o contador de um SIM ("1" ou "2") e sincroniza com o bot. */
    private fun resetarSim(sim: String) {
        ContadorStore(settings).resetSim(sim)
        settings.limparPausaOperacional()
        settings.servicoPausado = false
        SyrexLog.i("SETTINGS", "Contador SIM$sim resetado + pausa operacional limpa")
        try {
            val c = ContadorStore(settings)
            val p = com.meganet.syrex.data.PedidoStore(this)
            val f = com.meganet.syrex.data.FilaLocalStore(this)
            com.meganet.syrex.util.Heartbeat.enviarAgora(this, settings, c, p, f, "saldo")
        } catch (e: Exception) {
            Log.w(TAG, "heartbeat (reset contador SIM$sim): " + e.message)
        }
        Toast.makeText(this, "Contador SIM $sim resetado · pausa limpa", Toast.LENGTH_SHORT).show()
    }

    private fun setupSpinnerEntrega() {
        val spinner = spinnerModoEntrega ?: return
        val labels = listOf(
            "Automático (WS + poll)",
            "Só WebSocket",
            "Só Poll"
        )
        spinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )
    }

    private fun carregarValores() {
        Log.d(TAG, "Carregando valores…")

        etBotUrl.setText(settings.botUrl)
        etToken.setText(settings.token)

        spinnerModoEntrega?.setSelection(
            when (settings.modoEntrega) {
                SyrexSettings.ENTREGA_WS -> 1
                SyrexSettings.ENTREGA_POLL -> 2
                else -> 0
            }
        )

        etLimiteSim1.setText(settings.limiteSim1.toString())
        etLimiteSim2.setText(settings.limiteSim2.toString())
        etPollIntervalo.setText(settings.pollIntervaloSeg.toString())

        switchAgendamento.isChecked = settings.agendamentoAtivo
        horaLigarTemp = settings.horaLigar
        horaDesligarTemp = settings.horaDesligar
        tvHoraLigar.text = horaLigarTemp
        tvHoraDesligar.text = horaDesligarTemp

        switchVozAtiva.isChecked = settings.vozAtiva
        switchKeepAwake.isChecked = settings.keepAwakeAtivo
        switchKeepAwakeSoCorrente.isChecked = settings.keepAwakeSoComCorrente
        etVozIdioma.setText(settings.vozIdioma)
        etVozVelocidade.setText(settings.vozVelocidade.toString())

        etUssdRetries.setText(settings.ussdRetries.toString())
        etUssdTimeout.setText(settings.ussdTimeoutSeg.toString())
        etUssdTexto1.setText(settings.ussdTexto1)
        etUssdTexto2.setText(settings.ussdTexto2)
        etUssdTexto3.setText(settings.ussdTexto3)
        etUssdTexto4.setText(settings.ussdTexto4)
        etUssdTexto5.setText(settings.ussdTexto5)

        etPinReset.setText(settings.pinReset)

        tvSobreVersao.text = AppInfo.versaoCompleta(this)
        tvSobreModelo.text = AppInfo.modelo()
        tvSobreDeviceId.text = settings.deviceId
        tvSobreAutor.text = "Autor: ${AppInfo.autor()}"
        switchAlertas.isChecked = settings.alertasAtivos

        actualizarEstadoPermissoes()
        actualizarLicencaUI()
    }

    private fun actualizarLicencaUI() {
        val lic = licenseManager.estadoAtual()
        tvLicencaEstado.text = licenseManager.resumoUI()
        tvLicencaCliente.text = if (lic.clienteId.isBlank()) "—" else lic.clienteId
        tvLicencaExpira.text = if (lic.licencaAte.isBlank()) "—" else lic.licencaAte
    }

    private fun setupListeners() {
        btnGuardar.setOnClickListener { guardar() }
        findViewById<MaterialButton>(R.id.btnTestarBotSettings)?.setOnClickListener {
            testarLigacaoBotSettings()
        }

        // ── Catálogo de pacotes ──
        findViewById<MaterialButton>(R.id.btnAbrirPacotes).setOnClickListener {
            startActivity(Intent(this, PacotesActivity::class.java))
        }

        // ── Editor Visual USSD (v2.0) ──
        findViewById<MaterialButton>(R.id.btnAbrirEditorUssd)?.setOnClickListener {
            startActivity(Intent(this, UssdEditorActivity::class.java))
        }

        // ── Painel Syrex Intelligence ──
        findViewById<MaterialButton>(R.id.btnAbrirIntelligence)?.setOnClickListener {
            startActivity(Intent(this, IntelligenceActivity::class.java))
        }

        btnTestarVoz.setOnClickListener {
            SyrexLog.i("SETTINGS", "Testar voz")
            tts.recarregarConfiguracoes()
            tts.falar(VoiceEvent.SUCESSO)
            Toast.makeText(this, "A testar voz…", Toast.LENGTH_SHORT).show()
        }

        btnResetContadores.setOnClickListener {
            ContadorStore(settings).resetManual()
            settings.limparPausaOperacional()
            SyrexLog.i("SETTINGS", "Contadores reset + pausa operacional limpa")
            try {
                val c = ContadorStore(settings)
                val p = com.meganet.syrex.data.PedidoStore(this)
                val f = com.meganet.syrex.data.FilaLocalStore(this)
                com.meganet.syrex.util.Heartbeat.enviarAgora(this, settings, c, p, f, "saldo")
            } catch (e: Exception) {
                Log.w(TAG, "heartbeat (reset contadores): " + e.message)
            }
            Toast.makeText(this, "Contadores resetados · pausa limpa", Toast.LENGTH_SHORT).show()
        }

        btnLimparLogs.setOnClickListener {
            SyrexLog.limpar()
            SyrexLog.i("SETTINGS", "Logs limpos")
            Toast.makeText(this, "Logs limpos", Toast.LENGTH_SHORT).show()
        }

        tvHoraLigar.setOnClickListener {
            abrirTimePicker(horaLigarTemp) { novaHora ->
                horaLigarTemp = novaHora
                tvHoraLigar.text = novaHora
                SyrexLog.i("SETTINGS", "Hora ligar = $novaHora")
            }
        }
        tvHoraDesligar.setOnClickListener {
            abrirTimePicker(horaDesligarTemp) { novaHora ->
                horaDesligarTemp = novaHora
                tvHoraDesligar.text = novaHora
                SyrexLog.i("SETTINGS", "Hora desligar = $novaHora")
            }
        }

        btnRestaurarUssdPadrao.setOnClickListener { restaurarUssdPadrao() }
        btnAbrirAcessibilidade.setOnClickListener { PermissionsHelper.abrirAcessibilidade(this) }
        btnAbrirBateria.setOnClickListener { PermissionsHelper.abrirBateria(this) }
        btnAbrirPermissoes.setOnClickListener { PermissionsHelper.abrirDetalhesApp(this) }

        btnVerificarPermissoes.setOnClickListener {
            actualizarEstadoPermissoes()
            Toast.makeText(this, "Estado actualizado", Toast.LENGTH_SHORT).show()
        }

        btnCopiarDeviceId.setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Device ID", settings.deviceId))
            Toast.makeText(this, "Device ID copiado", Toast.LENGTH_SHORT).show()
        }

        btnRenovarLicenca.setOnClickListener {
            startActivity(Intent(this, LicencaActivity::class.java))
        }

        btnExportarBackup.setOnClickListener {
            exportarBackupLauncher.launch("syrex-backup.json")
        }
        btnImportarBackup.setOnClickListener {
            importarBackupLauncher.launch(arrayOf("*/*"))
        }

        findViewById<MaterialButton>(R.id.btnProcurarAtualizacao)?.setOnClickListener {
            AppUpdater.verificarManual(this)
        }
    }

    private fun abrirTimePicker(valorActual: String, onEscolha: (String) -> Unit) {
        val partes = valorActual.split(":")
        val h = partes.getOrNull(0)?.toIntOrNull() ?: 6
        val m = partes.getOrNull(1)?.toIntOrNull() ?: 30
        TimePickerDialog(
            this,
            { _, hora, minuto ->
                onEscolha(String.format("%02d:%02d", hora, minuto))
            },
            h, m, true
        ).show()
    }

    private fun restaurarUssdPadrao() {
        etUssdRetries.setText("2")
        etUssdTimeout.setText("5")
        etUssdTexto1.setText(UssdPassosPadrao.TEXTO_1_PADRAO)
        etUssdTexto2.setText(UssdPassosPadrao.TEXTO_2_PADRAO)
        etUssdTexto3.setText(UssdPassosPadrao.TEXTO_3_PADRAO)
        etUssdTexto4.setText(UssdPassosPadrao.TEXTO_4_PADRAO)
        etUssdTexto5.setText(UssdPassosPadrao.TEXTO_5_PADRAO)
        SyrexLog.i("SETTINGS", "Textos USSD restaurados para padrão")
        Toast.makeText(this, "Valores padrão restaurados", Toast.LENGTH_SHORT).show()
    }

    private fun actualizarEstadoPermissoes() {
        val estado = PermissionsHelper.estado(this)
        marcar(tvEstadoTelefone, estado.telefone, "Telefone")
        marcar(tvEstadoSms, estado.sms, "SMS")
        marcar(tvEstadoNotificacoes, estado.notificacoes, "Notificações")
        marcar(tvEstadoAcessibilidade, estado.acessibilidade, "Acessibilidade")
        marcar(tvEstadoOverlay, estado.overlay, "Sobrepor outras apps")
    }

    private fun marcar(view: TextView, ok: Boolean, nome: String) {
        if (ok) {
            view.text = "✓ $nome"
            view.setTextColor(0xFF00E5A0.toInt())
        } else {
            view.text = "✗ $nome"
            view.setTextColor(0xFFFF5252.toInt())
        }
    }

    private fun guardar() {
        val url = etBotUrl.text?.toString()?.trim().orEmpty()

        if (url.isEmpty()) {
            SyrexLog.w("SETTINGS", "Guardar cancelado: URL vazia")
            Toast.makeText(this, "URL obrigatória", Toast.LENGTH_SHORT).show()
            return
        }

        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            SyrexLog.w("SETTINGS", "Guardar cancelado: URL sem protocolo ($url)")
            Toast.makeText(this, "URL deve começar com http:// ou https://", Toast.LENGTH_LONG).show()
            return
        }

        settings.botUrl = url
        
        // v2.0: Removido o fallback para "Shanila". Se estiver vazio, fica vazio.
        settings.token = etToken.text?.toString()?.trim().orEmpty()

        settings.modoEntrega = when (spinnerModoEntrega?.selectedItemPosition ?: 0) {
            1 -> SyrexSettings.ENTREGA_WS
            2 -> SyrexSettings.ENTREGA_POLL
            else -> SyrexSettings.ENTREGA_AUTO
        }

        settings.limiteSim1 = etLimiteSim1.text?.toString()?.toIntOrNull()?.coerceIn(1, 999) ?: 10
        settings.limiteSim2 = etLimiteSim2.text?.toString()?.toIntOrNull()?.coerceIn(1, 999) ?: 10
        settings.pollIntervaloSeg = etPollIntervalo.text?.toString()?.toIntOrNull()
            ?.coerceIn(5, 300) ?: 15

        settings.agendamentoAtivo = switchAgendamento.isChecked
        settings.horaLigar = horaLigarTemp
        settings.horaDesligar = horaDesligarTemp

        settings.vozAtiva = switchVozAtiva.isChecked
        settings.keepAwakeAtivo = switchKeepAwake.isChecked
        settings.keepAwakeSoComCorrente = switchKeepAwakeSoCorrente.isChecked
        settings.alertasAtivos = switchAlertas.isChecked
        settings.vozIdioma = etVozIdioma.text?.toString()?.trim().orEmpty().ifBlank { "pt-PT" }
        settings.vozVelocidade = (etVozVelocidade.text?.toString()?.toFloatOrNull() ?: 1.2f)
            .coerceIn(0.5f, 2.0f)

        settings.ussdRetries = etUssdRetries.text?.toString()?.toIntOrNull()?.coerceIn(1, 5) ?: 2
        settings.ussdTimeoutSeg = etUssdTimeout.text?.toString()?.toIntOrNull()?.coerceIn(2, 30) ?: 5
        settings.ussdTexto1 = etUssdTexto1.text?.toString()?.trim().orEmpty()
            .ifBlank { UssdPassosPadrao.TEXTO_1_PADRAO }
        settings.ussdTexto2 = etUssdTexto2.text?.toString()?.trim().orEmpty()
            .ifBlank { UssdPassosPadrao.TEXTO_2_PADRAO }
        settings.ussdTexto3 = etUssdTexto3.text?.toString()?.trim().orEmpty()
            .ifBlank { UssdPassosPadrao.TEXTO_3_PADRAO }
        settings.ussdTexto4 = etUssdTexto4.text?.toString()?.trim().orEmpty()
            .ifBlank { UssdPassosPadrao.TEXTO_4_PADRAO }
        settings.ussdTexto5 = etUssdTexto5.text?.toString()?.trim().orEmpty()
            .ifBlank { UssdPassosPadrao.TEXTO_5_PADRAO }

        settings.pinReset = etPinReset.text?.toString()?.trim().orEmpty().ifBlank { "0000" }

        SyrexLog.i(
            "SETTINGS",
            "Guardado: modo=${settings.modoEntrega} limite1=${settings.limiteSim1} " +
                "limite2=${settings.limiteSim2} poll=${settings.pollIntervaloSeg}s " +
                "voz=${settings.vozAtiva} agend=${settings.agendamentoAtivo}"
        )
        Log.d(TAG, "GUARDADO modo=${settings.modoEntrega}")

        tts.recarregarConfiguracoes()

        // Sincronizar com o bot: limites/contadores podem ter mudado.
        try {
            val c = ContadorStore(settings)
            val p = com.meganet.syrex.data.PedidoStore(this)
            val f = com.meganet.syrex.data.FilaLocalStore(this)
            com.meganet.syrex.util.Heartbeat.enviarAgora(this, settings, c, p, f, "saldo")
        } catch (e: Exception) {
            Log.w(TAG, "heartbeat (guardar): " + e.message)
        }

        val avisoTimeout = if (settings.ussdTimeoutSeg < 5) " (⚠ timeout USSD baixo: ${settings.ussdTimeoutSeg}s)" else ""
        val msgSave = if (com.meganet.syrex.service.ExecutorService.isRunning) {
            "Definições guardadas e aplicadas ao motor ✓$avisoTimeout"
        } else {
            "Definições guardadas ✓$avisoTimeout"
        }
        Toast.makeText(this, msgSave, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun testarLigacaoBotSettings() {
        val url = etBotUrl.text?.toString()?.trim().orEmpty()
        val tvRes = findViewById<TextView>(R.id.tvTesteBotResultado)
        val btn = findViewById<MaterialButton>(R.id.btnTestarBotSettings)
        if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            tvRes?.visibility = android.view.View.VISIBLE
            tvRes?.text = "✕ URL inválida — deve começar por http:// ou https://"
            tvRes?.setTextColor(0xFFFF4D6D.toInt())
            return
        }
        btn?.isEnabled = false
        tvRes?.visibility = android.view.View.VISIBLE
        tvRes?.text = "⏳ A testar ligação a $url…"
        tvRes?.setTextColor(0xFF4FC3F7.toInt())

        Thread {
            val t0 = System.currentTimeMillis()
            val (ok, msg) = try {
                val resp = kotlinx.coroutines.runBlocking {
                    com.meganet.syrex.api.ApiClient.get(url).vinculo(settings.deviceId, "Bearer " + settings.tokenEfetivo())
                }
                val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                if (resp.isSuccessful) {
                    true to "✓ Bot acessível em ${lat}ms (HTTP ${resp.code()})"
                } else {
                    false to "⚠ Bot respondeu HTTP ${resp.code()} em ${lat}ms"
                }
            } catch (e: Exception) {
                val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                false to "✕ Sem ligação após ${lat}ms: ${e.message?.take(90) ?: "erro de rede"}"
            }
            runOnUiThread {
                btn?.isEnabled = true
                tvRes?.visibility = android.view.View.VISIBLE
                tvRes?.text = msg
                tvRes?.setTextColor(if (ok) 0xFF00F59D.toInt() else 0xFFFF4D6D.toInt())
            }
        }.start()
    }
}
