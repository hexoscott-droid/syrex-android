package com.meganet.syrex

import android.util.Log

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.gson.JsonObject
import com.meganet.syrex.api.ApiClient
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.data.MotivoSim
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.license.LicenseManager
import com.meganet.syrex.model.Pedido
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.products.PackageCatalog
import com.meganet.syrex.service.ExecutorService
import com.meganet.syrex.service.RemoteSupportService
import com.meganet.syrex.remote.RemoteSupportHolder
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.stats.StatsManager
import com.meganet.syrex.ui.DonutChartView
import com.meganet.syrex.ui.LicencaActivity
import com.meganet.syrex.ui.LicencaBloqueadaActivity
import com.meganet.syrex.ui.PairingActivity
import com.meganet.syrex.ui.PedidoAdapter
import com.meganet.syrex.ui.ErrorsActivity
import com.meganet.syrex.ui.SettingsActivity
import com.meganet.syrex.ui.TimelineActivity
import com.meganet.syrex.update.AppUpdater
import com.meganet.syrex.ussd.SyrexAccessibilityService
import com.meganet.syrex.ussd.TransferEngine
import com.meganet.syrex.ussd.TransferRequest
import com.meganet.syrex.ussd.TransferResult
import com.meganet.syrex.ussd.UssdHelper
import com.meganet.syrex.util.DeviceId
import com.meganet.syrex.util.LiveState
import com.meganet.syrex.util.Formatters
import com.meganet.syrex.util.NetworkGate
import com.meganet.syrex.voice.TtsManager
import com.meganet.syrex.voice.VoiceEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity() {
    private val handlerRefresh = android.os.Handler(android.os.Looper.getMainLooper())
    private val runnableRefresh = object : Runnable {
        override fun run() {
            try {
                if (abaAtual == ABA_PEDIDOS) actualizarPedidosUI()
                // 3.2: idades dos canais e a sessão de suporte seguem ao segundo
                if (abaAtual == ABA_SISTEMA) actualizarSistemaUI()
                if (abaAtual == ABA_SUPORTE) actualizarSuporteUI()
            } catch (e: Exception) {
                Log.w("MainActivity", "refresh pedidos: ${e.message}")
            }
            handlerRefresh.postDelayed(this, 2000L)
        }
    }

    // v2.5 — Live card: 500ms quando activo, 2s quando inactivo
    private val handlerLive = android.os.Handler(android.os.Looper.getMainLooper())
    private val runnableLive = object : Runnable {
        override fun run() {
            try {
                actualizarLiveCard()
            } catch (e: Exception) {
                Log.w("MainActivity", "live: ${e.message}")
            }
            val proxDelay = if (LiveState.estaAtivo()) 500L else 2000L
            handlerLive.postDelayed(this, proxDelay)
        }
    }


    companion object {
        // v3.0 · ordem das 5 abas do menu: Início, Pedidos, Saldos, Suporte, Sistema.
        // Estatísticas e Diagnóstico ficam fora do menu, mas continuam a abrir a partir do Suporte.
        private const val ABA_OPERACAO = 0
        private const val ABA_PEDIDOS = 1
        private const val ABA_SALDOS = 2
        private const val ABA_SUPORTE = 3
        private const val ABA_ESTATISTICAS = 4
        private const val ABA_SISTEMA = 5
        private const val ABA_DIAGNOSTICO = 6

        private const val FILTRO_TODOS = 0
        private const val FILTRO_HOJE = 1
        private const val FILTRO_SEMANA = 2
        private const val FILTRO_MES = 3

        private const val STATUS_TODOS = 0
        private const val STATUS_OK = 1
        private const val STATUS_ERRO = 2
        private const val STATUS_INDET = 3
        private const val STATUS_FILA = 4

        private const val SWIPE_VELOCITY_MIN = 400f
        private const val SWIPE_HORIZONTAL_RATIO = 2.0f
        private const val ANIM_DURATION_MS = 150L
    }

    // Header
    private lateinit var tvDeviceId: TextView
    private lateinit var btnVoiceToggle: ImageView
    private lateinit var btnSettings: ImageView

    private lateinit var dotOnline: View
    private lateinit var tvOnlineStatus: TextView

    // Navegação inferior
    private lateinit var navOperacao: TextView
    private lateinit var navPedidos: TextView
    private lateinit var navSistema: TextView
    private lateinit var navSuporte: TextView

    // 3.2 · canais do bot (Sistema): idades medidas neste ecrã, sem inventar
    private var canalWsAnterior = ""
    private var canalWsDesde = 0L
    private var canalMotorAnterior = ""
    private var canalMotorDesde = 0L
    private var canalHbAnterior = 0L
    private var canalHbDesde = 0L
    private var inicioPartilha = 0L

    // Contentores de aba
    private lateinit var contentFrame: FrameLayout
    private lateinit var contentOperacao: View
    private lateinit var contentPedidos: View
    private lateinit var contentEstatisticas: View
    private lateinit var contentSistema: View
    private lateinit var contentSaldos: View
    private lateinit var contentSuporte: View
    private lateinit var contentDiagnostico: View
    private lateinit var navSaldos: TextView

    private var abaAtual: Int = ABA_OPERACAO
    private var ultimoAvisoTimeoutRef: String = ""
    private var pulseAnimator: android.animation.ObjectAnimator? = null

    // Pedidos — filtros + pesquisa + resumo + lista
    private lateinit var rvPedidos: RecyclerView
    private lateinit var chipFiltroPedidos: ChipGroup
    private var chipFiltroStatusPedidos: ChipGroup? = null
    private var etPesquisaPedidos: EditText? = null
    private var btnLimparPesquisa: TextView? = null
    private var tvResumoPedidos: TextView? = null
    private lateinit var pedidoAdapter: PedidoAdapter
    private var filtroPedido: Int = FILTRO_TODOS
    private var filtroStatusPedido: Int = STATUS_TODOS
    private var pesquisaPedidosTexto: String = ""

    // FAB
    private lateinit var fabAddSaldo: FloatingActionButton

    // Motor
    private lateinit var tvMotorStatus: TextView
    private lateinit var tvMotorSince: TextView
    private lateinit var btnMotorToggle: MaterialButton
    private lateinit var btnResetContadores: MaterialButton

    // Hoje
    private lateinit var tvTotalMb: TextView
    private lateinit var tvPedidosCount: TextView
    private lateinit var tvOkCount: TextView
    private lateinit var tvFailCount: TextView
    private lateinit var progressLimit: LinearProgressIndicator
    private lateinit var tvLimitRemaining: TextView

    // Saldo
    private lateinit var tvSim1Mb: TextView
    private lateinit var tvSim1Mt: TextView
    private lateinit var tvSim1Count: TextView
    private lateinit var tvSim1Age: TextView
    private lateinit var dotSim1: View
    private lateinit var tvSim2Mb: TextView
    private lateinit var tvSim2Mt: TextView
    private lateinit var tvSim2Count: TextView
    private lateinit var tvSim2Age: TextView
    private lateinit var dotSim2: View
    private lateinit var tvSim1Credito: TextView
    private lateinit var tvSim2Credito: TextView
    private lateinit var btnConsultarSim1: MaterialButton
    private lateinit var btnConsultarSim2: MaterialButton
    private lateinit var spinnerSim: Spinner
    private lateinit var spinnerTipo: Spinner
    private lateinit var etAdicionarMb: EditText
    private lateinit var btnAdicionarMb: MaterialButton
    private lateinit var btnRefreshBalance: MaterialButton

    // v3.0 — cartão principal do Início
    private lateinit var heroCard: View
    private lateinit var tvHeroSimPill: TextView
    private lateinit var tvHeroSaldo: TextView
    private lateinit var tvHeroUnidade: TextView
    private lateinit var tvHeroIdade: TextView
    private lateinit var tvHeroEnvios: TextView
    private lateinit var tvHeroCredito: TextView
    private lateinit var heroSpark: com.meganet.syrex.ui.views.SparklineView
    private lateinit var heroSimDot1: View
    private lateinit var heroSimDot2: View
    private var heroSimAtual = 1

    // Pedidos — cabeçalho e empty state
    private lateinit var tvPedidosList: TextView
    private lateinit var btnVerTodosPedidos: TextView
    private lateinit var btnLimparPedidos: TextView

    // Acções

    // Última operação
    private lateinit var tvUltimaOperacao: TextView

    // Estatísticas avançadas
    private lateinit var donutChart: DonutChartView
    private lateinit var tvLegendaDiario: TextView
    private lateinit var tvLegendaSemanal: TextView
    private lateinit var tvLegendaMensal: TextView
    private lateinit var progressSim1: LinearProgressIndicator
    private lateinit var progressSim2: LinearProgressIndicator
    private lateinit var tvUsoSim1: TextView
    private lateinit var tvUsoSim2: TextView

    // Sistema
    private lateinit var dotSistema: View
    private lateinit var tvSistemaStatus: TextView
    private lateinit var tvRedeStatus: TextView
    private lateinit var tvBateriaStatus: TextView
    private lateinit var tvMemoriaStatus: TextView
    private lateinit var tvSistemaInfo: TextView
    private lateinit var btnDiagnosticoSistema: MaterialButton
    private lateinit var btnExecutar: MaterialButton
    private var diagnosticoEmCurso = false

    // Logs
    private lateinit var tvStatus: TextView
    private lateinit var btnCopyLogs: TextView
    private lateinit var btnShareLogs: TextView

    // Dependências
    private lateinit var settings: SyrexSettings
    private lateinit var contador: ContadorStore
    private lateinit var stats: StatsManager
    private lateinit var pedidos: PedidoStore
    private lateinit var filaLocal: FilaLocalStore
    private lateinit var tts: TtsManager
    private lateinit var transferEngine: TransferEngine
    private lateinit var licenseManager: LicenseManager

    private val reqCall = 1001
    private var busy = false
    private var uiRefreshJob: Job? = null

    private lateinit var gestureDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FLAG_SECURE removido — utilizadores podem tirar screenshot para reportar erros
atualizarKeepScreenOn()
        setContentView(R.layout.activity_main)

        settings = SyrexSettings(this)
        com.meganet.syrex.util.CacheSync.registrar(this)
        contador = ContadorStore(settings)
        stats = StatsManager(settings)
        pedidos = PedidoStore(this)
        filaLocal = FilaLocalStore(this)
        tts = TtsManager.get(this, settings)
        transferEngine = TransferEngine(this)
        licenseManager = LicenseManager(this, settings)

        // ── Catálogo editável: garante que o PackageCatalog delega
        //    no PackageStore (JSON em prefs) em vez de usar o default hardcoded.
        PackageCatalog.init(this)

        DeviceId.ensure(this, settings)

        verificarLicencaUI()

        reconciliarEstadoMotor()

        bindViews()
        setupSpinner()
        setupRecyclerPedidos()
        setupSwipeGesture()

        if (!ExecutorService.isRunning) {
            val recuperacao = pedidos.recuperarInterrompidos()
            if (recuperacao.pendentesSeguros > 0) {
                appendLog("${recuperacao.pendentesSeguros} pedido(s) recuperado(s) antes do USSD.")
            }
            if (recuperacao.indeterminados > 0) {
                appendLog(
                    "⚠ ${recuperacao.indeterminados} pedido(s) interrompido(s) durante USSD. " +
                        "Resultado desconhecido; não reenviar sem verificar."
                )
            }
        }

        actualizarVinculoUI()
        stats.resetSeNovoDia()
        setupListeners()

        mostrarAba(ABA_OPERACAO, comAnimacao = false)

        actualizarTudo()
        iniciarRefreshUI()

        // v3.0: abertura animada. Não atrasa nada do que já arrancou.
        correrAbertura(savedInstanceState)

        // Sincronização silenciosa com o SYNTRA ao abrir a app.
        lifecycleScope.launch {
            licenseManager.sincronizarEstado(forcar = true)
            verificarLicencaUI(forcar = true)
        }

        // Verificação de atualização do app (no máximo 1x/24h).
        AppUpdater.verificarAoAbrir(this)

        if (!UssdHelper.hasCallPermission(this)) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE),
                reqCall
            )
        }
    }

    /**
     * Bloqueio de licença (nunca por rede): servidor confirmou inativa ou data local expirou.
     * Sem licença nenhuma → ecrã de vinculação por conta SYNTRA.
     */
    private var ultimaVerificacaoLicenca = 0L

    private fun verificarLicencaUI(forcar: Boolean = false) {
        val agora = System.currentTimeMillis()
        if (!forcar && agora - ultimaVerificacaoLicenca < 3_000L) return
        ultimaVerificacaoLicenca = agora

        if (licenseManager.motivoBloqueio() != null) {
            if (!LicencaBloqueadaActivity.isAtivo) {
                startActivity(Intent(this, LicencaBloqueadaActivity::class.java))
            }
            return
        }
        if (licenseManager.precisaDeActivar()) {
            startActivity(Intent(this, LicencaActivity::class.java))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2001 && resultCode == RESULT_OK && data != null) {
            com.meganet.syrex.remote.RemoteSupportConsent.set(resultCode, data)
            com.meganet.syrex.remote.RemoteSupportConsent.setAutoShare(this, true)
            com.meganet.syrex.remote.RemoteSupportPending.set(resultCode, data)
            RemoteSupportService.start(this, resultCode, data)
            appendLog("▶ Partilha de ecrã iniciada")
        } else if (requestCode == 2001) {
            appendLog("Partilha de ecrã cancelada")
        }
    }

    override fun onResume() {
        super.onResume()
        com.meganet.syrex.remote.RemoteSupportConsent.autoStartIfEnabled(this)
        verificarLicencaUI()
        com.meganet.syrex.util.AlertaNotifier.verificarLicenca(this)
        handlerRefresh.removeCallbacks(runnableRefresh)
        handlerLive.removeCallbacks(runnableLive)
        handlerRefresh.postDelayed(runnableRefresh, 2000L)
        handlerLive.postDelayed(runnableLive, 500L)
        atualizarKeepScreenOn()
        NetworkGate.init(this)
        reconciliarEstadoMotor()
        AppUpdater.retomarPendente(this)
        try {
            com.meganet.syrex.data.SimCardTracker.verificarTroca(this)
        } catch (_: Exception) {
        }
        actualizarTudo()
        actualizarIconeVoz()
        actualizarVinculoUI()
        mostrarAba(abaAtual, comAnimacao = false)
    }

    // v2.0: aplica/remove FLAG_KEEP_SCREEN_ON conforme settings + corrente
    private fun atualizarKeepScreenOn() {
        try {
            val ativo = settings.keepAwakeAtivo
            val soComCorrente = settings.keepAwakeSoComCorrente
            val aplicar = ativo && (!soComCorrente || estaACarregar())

            if (aplicar) {
                window.addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            } else {
                window.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            }
        } catch (e: Exception) {
            android.util.Log.w("SyrexMain", "atualizarKeepScreenOn: ${e.message}")
        }
    }

    private fun estaACarregar(): Boolean {
        return try {
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            bm.isCharging
        } catch (_: Exception) {
            false
        }
    }

    override fun onPause() {
        handlerRefresh.removeCallbacks(runnableRefresh)
        handlerLive.removeCallbacks(runnableLive)
        super.onPause()
    }

    override fun onDestroy() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        uiRefreshJob?.cancel()
        handlerRefresh.removeCallbacks(runnableRefresh)
        handlerLive.removeCallbacks(runnableLive)
        super.onDestroy()
    }

    private fun reconciliarEstadoMotor() {
        val servicoRealmenteAtivo = ExecutorService.isRunning
        val settingsDizAtivo = settings.servicoACorrer || settings.motorOn

        if (settingsDizAtivo && !servicoRealmenteAtivo) {
            settings.servicoACorrer = false
            settings.motorOn = false
            settings.servicoPausado = false
        }
    }

    private fun bindViews() {
        tvDeviceId        = findViewById(R.id.tvDeviceId)
        btnVoiceToggle    = findViewById(R.id.btnVoiceToggle)
        btnSettings       = findViewById(R.id.btnSettings)

        dotOnline         = findViewById(R.id.dotOnline)
        tvOnlineStatus    = findViewById(R.id.tvOnlineStatus)

        navOperacao       = findViewById(R.id.navOperacao)
        navPedidos        = findViewById(R.id.navPedidos)
        navSistema        = findViewById(R.id.navSistema)

        contentFrame         = findViewById(R.id.contentFrame)
        contentOperacao      = findViewById(R.id.contentOperacao)
        contentPedidos       = findViewById(R.id.contentPedidos)
        contentEstatisticas  = findViewById(R.id.contentEstatisticas)
        contentSistema       = findViewById(R.id.contentSistema)
        contentSaldos        = findViewById(R.id.contentSaldos)
        contentSuporte       = findViewById(R.id.contentSuporte)
        contentDiagnostico   = findViewById(R.id.contentDiagnostico)
        navSaldos            = findViewById(R.id.navSaldos)
        navSuporte           = findViewById(R.id.navSuporte)

        rvPedidos               = findViewById(R.id.rvPedidos)
        chipFiltroPedidos       = findViewById(R.id.chipFiltroPedidos)
        chipFiltroStatusPedidos = findViewById(R.id.chipFiltroStatusPedidos)
        etPesquisaPedidos       = findViewById(R.id.etPesquisaPedidos)
        btnLimparPesquisa       = findViewById(R.id.btnLimparPesquisa)
        tvResumoPedidos         = findViewById(R.id.tvResumoPedidos)
        tvPedidosList           = findViewById(R.id.tvPedidosList)
        btnVerTodosPedidos      = findViewById(R.id.btnVerTodosPedidos)
        btnLimparPedidos        = findViewById(R.id.btnLimparPedidos)

        fabAddSaldo        = findViewById(R.id.fabAddSaldo)

        tvMotorStatus     = findViewById(R.id.tvMotorStatus)
        tvMotorSince      = findViewById(R.id.tvMotorSince)
        btnMotorToggle    = findViewById(R.id.btnMotorToggle)
        btnResetContadores = findViewById(R.id.btnResetContadores)

        tvTotalMb         = findViewById(R.id.tvTotalMb)
        tvPedidosCount    = findViewById(R.id.tvPedidosCount)
        tvOkCount         = findViewById(R.id.tvOkCount)
        tvFailCount       = findViewById(R.id.tvFailCount)
        progressLimit     = findViewById(R.id.progressLimit)
        tvLimitRemaining  = findViewById(R.id.tvLimitRemaining)

        tvSim1Mb          = findViewById(R.id.tvSim1Mb)
        tvSim1Mt          = findViewById(R.id.tvSim1Mt)
        tvSim1Count       = findViewById(R.id.tvSim1Count)
        tvSim1Age         = findViewById(R.id.tvSim1Age)
        dotSim1           = findViewById(R.id.dotSim1)
        tvSim2Mb          = findViewById(R.id.tvSim2Mb)
        tvSim2Mt          = findViewById(R.id.tvSim2Mt)
        tvSim2Count       = findViewById(R.id.tvSim2Count)
        tvSim2Age         = findViewById(R.id.tvSim2Age)
        dotSim2           = findViewById(R.id.dotSim2)
        tvSim1Credito     = findViewById(R.id.tvSim1Credito)
        tvSim2Credito     = findViewById(R.id.tvSim2Credito)
        btnConsultarSim1  = findViewById(R.id.btnConsultarSim1)
        btnConsultarSim2  = findViewById(R.id.btnConsultarSim2)
        spinnerSim        = findViewById(R.id.spinnerSim)
        spinnerTipo       = findViewById(R.id.spinnerTipo)
        etAdicionarMb     = findViewById(R.id.etAdicionarMb)
        btnAdicionarMb    = findViewById(R.id.btnAdicionarMb)
        btnRefreshBalance = findViewById(R.id.btnRefreshBalance)

        heroCard          = findViewById(R.id.heroCard)
        tvHeroSimPill     = findViewById(R.id.tvHeroSimPill)
        tvHeroSaldo       = findViewById(R.id.tvHeroSaldo)
        tvHeroUnidade     = findViewById(R.id.tvHeroUnidade)
        tvHeroIdade       = findViewById(R.id.tvHeroIdade)
        tvHeroEnvios      = findViewById(R.id.tvHeroEnvios)
        tvHeroCredito     = findViewById(R.id.tvHeroCredito)
        heroSpark         = findViewById(R.id.heroSpark)
        heroSimDot1       = findViewById(R.id.heroSimDot1)
        heroSimDot2       = findViewById(R.id.heroSimDot2)


        tvUltimaOperacao  = findViewById(R.id.tvUltimaOperacao)

        donutChart        = findViewById(R.id.donutChart)
        tvLegendaDiario   = findViewById(R.id.tvLegendaDiario)
        tvLegendaSemanal  = findViewById(R.id.tvLegendaSemanal)
        tvLegendaMensal   = findViewById(R.id.tvLegendaMensal)
        progressSim1      = findViewById(R.id.progressSim1)
        progressSim2      = findViewById(R.id.progressSim2)
        tvUsoSim1         = findViewById(R.id.tvUsoSim1)
        tvUsoSim2         = findViewById(R.id.tvUsoSim2)

        dotSistema           = findViewById(R.id.dotSistema)
        tvSistemaStatus      = findViewById(R.id.tvSistemaStatus)
        tvRedeStatus         = findViewById(R.id.tvRedeStatus)
        tvBateriaStatus      = findViewById(R.id.tvBateriaStatus)
        tvMemoriaStatus      = findViewById(R.id.tvMemoriaStatus)
        tvSistemaInfo        = findViewById(R.id.tvSistemaInfo)
        btnDiagnosticoSistema = findViewById(R.id.btnDiagnosticoSistema)
        btnExecutar          = findViewById(R.id.btnExecutar)

        tvStatus          = findViewById(R.id.tvStatus)
        btnCopyLogs       = findViewById(R.id.btnCopyLogs)
        btnShareLogs      = findViewById(R.id.btnShareLogs)
    }

    private fun setupSpinner() {
        val adapterSim = ArrayAdapter.createFromResource(
            this,
            R.array.sim_opcoes,
            android.R.layout.simple_spinner_item
        )
        adapterSim.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerSim.adapter = adapterSim

        val adapterTipo = ArrayAdapter.createFromResource(
            this,
            R.array.tipo_saldo_opcoes,
            android.R.layout.simple_spinner_item
        )
        adapterTipo.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerTipo.adapter = adapterTipo
    }

    /** Lê a fila local (ainda por processar) como Pedido, para mostrar no topo da aba Pedidos */
    private fun pedidosDaFilaLocal(): List<Pedido> {
        return try {
            filaLocal.listarJson().mapNotNull { json ->
                try {
                    val o = org.json.JSONObject(json)
                    val tipo = try {
                        TipoPacote.valueOf(o.optString("tipoPacote", "DIARIO"))
                    } catch (_: Exception) { TipoPacote.DIARIO }
                    Pedido(
                        ref = o.optString("ref", ""),
                        numero = o.optString("numero", ""),
                        mb = o.optInt("mb", 0),
                        sim = o.optString("sim", "1"),
                        tentativa = o.optInt("tentativa", 1),
                        status = Pedido.Status.PENDENTE,
                        motivo = "Em fila local",
                        criadoEm = System.currentTimeMillis(),
                        tipoPacote = tipo,
                        produtoId = o.optString("produtoId", ""),
                        precoMT = o.optInt("precoMT", 0)
                    )
                } catch (_: Exception) { null }
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun setupRecyclerPedidos() {
        pedidoAdapter = PedidoAdapter(
            onItemClick = { p -> mostrarDetalhePedido(p) },
            onItemLongClick = { p -> copiarResumoCurtoPedido(p) }
        )
        rvPedidos.layoutManager = LinearLayoutManager(this)
        rvPedidos.adapter = pedidoAdapter
    }

    private fun copiarResumoCurtoPedido(p: Pedido) {
        val numeroFmt = Formatters.numeroCompleto(p.numero)
        val dur = com.meganet.syrex.util.ErrorTranslator.formatarDuracao(p.criadoEm, p.concluidoEm)
        val resumo = buildString {
            append("$numeroFmt · ${Formatters.mb(p.mb)} MB · SIM ${p.sim} · ${p.status.name}")
            if (dur.isNotBlank()) append(" ($dur)")
            val m = com.meganet.syrex.util.ErrorTranslator.resumoCurto(p)
            if (m.isNotBlank() && p.status != Pedido.Status.OK) append(" — $m")
        }
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("Syrex ${p.ref}", resumo))
        Toast.makeText(this, "Copiado: $numeroFmt", Toast.LENGTH_SHORT).show()
    }

    // ============================================================
    // SWIPE ENTRE ABAS
    // ============================================================

    @SuppressLint("ClickableViewAccessibility") // Swipe nav — não precisa de TalkBack click
    private fun setupSwipeGesture() {
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
            ): Boolean {
                if (e1 == null) return false

                val deltaX = e2.x - e1.x
                val deltaY = e2.y - e1.y

                if (abs(deltaX) < abs(deltaY) * SWIPE_HORIZONTAL_RATIO) return false
                if (abs(velocityX) < SWIPE_VELOCITY_MIN) return false
                if (abs(deltaX) < 120f) return false

                if (velocityX > 0) {
                    if (abaAtual > ABA_OPERACAO) mostrarAba(abaAtual - 1)
                } else {
                    if (abaAtual < ABA_SISTEMA) mostrarAba(abaAtual + 1)
                }
                return true
            }
        })

        contentFrame.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            false
        }
    }

    private fun setupListeners() {
        heroCard.setOnClickListener {
            // Alterna SIM 1 ↔ SIM 2 no cartão principal.
            heroSimAtual = if (heroSimAtual == 1) 2 else 1
            atualizarHeroUI()
        }
        navOperacao.setOnClickListener { mostrarAba(ABA_OPERACAO) }
        navPedidos.setOnClickListener { mostrarAba(ABA_PEDIDOS) }
        navSistema.setOnClickListener { mostrarAba(ABA_SISTEMA) }
        navSuporte.setOnClickListener { mostrarAba(ABA_SUPORTE) }

        // v3.0 · aba Suporte: usa as acções que já existem, sem lógica nova.
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSuportePartilhar)
            ?.setOnClickListener { alternarPartilhaEcra() }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSuporteAutorizar)
            ?.setOnClickListener { autorizarDono30min() }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSuporteDiagnostico)
            ?.setOnClickListener { mostrarAba(ABA_DIAGNOSTICO) }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSuporteEstatisticas)
            ?.setOnClickListener { mostrarAba(ABA_ESTATISTICAS) }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSuporteDefinicoes)
            ?.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        navSaldos.setOnClickListener { mostrarAba(ABA_SALDOS) }
        // 3.2 · a faixa "por confirmar" abre Pedidos já filtrado
        findViewById<View>(R.id.cardPorConfirmar)?.setOnClickListener {
            mostrarAba(ABA_PEDIDOS)
            findViewById<com.google.android.material.chip.Chip>(R.id.chipStatusIndet)?.isChecked = true
        }

        chipFiltroPedidos.setOnCheckedStateChangeListener { _, checkedIds ->
            filtroPedido = when (checkedIds.firstOrNull()) {
                R.id.chipHoje   -> FILTRO_HOJE
                R.id.chipSemana -> FILTRO_SEMANA
                R.id.chipMes    -> FILTRO_MES
                else            -> FILTRO_TODOS
            }
            actualizarPedidosUI()
        }

        chipFiltroStatusPedidos?.setOnCheckedStateChangeListener { _, checkedIds ->
            filtroStatusPedido = when (checkedIds.firstOrNull()) {
                R.id.chipStatusOk    -> STATUS_OK
                R.id.chipStatusErro  -> STATUS_ERRO
                R.id.chipStatusIndet -> STATUS_INDET
                R.id.chipStatusFila  -> STATUS_FILA
                else                 -> STATUS_TODOS
            }
            actualizarPedidosUI()
        }

        etPesquisaPedidos?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                pesquisaPedidosTexto = s?.toString()?.trim().orEmpty()
                btnLimparPesquisa?.visibility = if (pesquisaPedidosTexto.isNotBlank()) View.VISIBLE else View.GONE
                actualizarPedidosUI()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })

        btnLimparPesquisa?.setOnClickListener {
            etPesquisaPedidos?.setText("")
        }

        tvUltimaOperacao.setOnClickListener {
            val ultimo = pedidos.ultimos(1).firstOrNull()
            if (ultimo != null) mostrarDetalhePedido(ultimo)
        }

        findViewById<View>(R.id.tvLink24h)?.setOnClickListener { mostrarAba(ABA_PEDIDOS) }
        findViewById<View>(R.id.tvLinkFila)?.setOnClickListener { mostrarAba(ABA_PEDIDOS) }

        fabAddSaldo.setOnClickListener { abrirDialogSaldoRapido() }

        btnMotorToggle.setOnClickListener { toggleMotor() }
        btnResetContadores.setOnClickListener { pedirResetContadores() }
        btnRefreshBalance.setOnClickListener { consultarAmbosSims() }
        btnConsultarSim1.setOnClickListener { consultarSim("1") }
        btnConsultarSim2.setOnClickListener { consultarSim("2") }
        btnAdicionarMb.setOnClickListener { adicionarSaldoManual() }


        // v2.2 — abas Saldos / Diagnóstico
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSaldosConsultar1)
            ?.setOnClickListener { consultarSim("1") }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSaldosConsultar2)
            ?.setOnClickListener { consultarSim("2") }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSaldosConsultarAmbos)
            ?.setOnClickListener { consultarAmbosSims() }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnSaldosAdicionar)
            ?.setOnClickListener { abrirDialogSaldoRapido() }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDiagTestarBot)
            ?.setOnClickListener { testarLigacaoBot(mostrarNoDiag = true) }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDiagActualizar)
            ?.setOnClickListener { actualizarDiagnosticoUI() }
        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnDiagExportar)
            ?.setOnClickListener { exportarRelatorioDiagnostico() }

        // v3.5 — Sintonia Bot + Alertas Home + Exportação Diária + Toque Longo Device ID
        findViewById<MaterialButton>(R.id.btnSyncBot)?.setOnClickListener {
            testarLigacaoBot(mostrarNoDiag = false)
        }
        findViewById<View>(R.id.cardAtencaoHome)?.setOnClickListener {
            abrirAcaoAtencaoHome()
        }
        findViewById<MaterialButton>(R.id.btnExportarResumoDiario)?.setOnClickListener {
            exportarResumoDiario()
        }


        findViewById<com.google.android.material.button.MaterialButton>(R.id.btnVerErros)
            ?.setOnClickListener {
                startActivity(Intent(this, ErrorsActivity::class.java))
            }

        btnDiagnosticoSistema.setOnClickListener { testDiagnostico() }
        btnExecutar.setOnClickListener {
            actualizarSistemaUI()
            appendLog(
                "Self-test: rede=${if (NetworkGate.isOnline) "OK" else "OFF"} · " +
                    "motor=${if (ExecutorService.isRunning) "ON" else "OFF"} · " +
                    "acess=${if (SyrexAccessibilityService.isEnabled()) "ON" else "OFF"}"
            )
            Toast.makeText(this, "Sistema verificado ✓", Toast.LENGTH_SHORT).show()
        }

        btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        btnVoiceToggle.setOnClickListener {
            settings.vozAtiva = !settings.vozAtiva
            actualizarIconeVoz()
            appendLog(if (settings.vozAtiva) "Voz ligada" else "Voz desligada")
        }

        tvDeviceId.isClickable = true
        tvDeviceId.isFocusable = true
        tvDeviceId.setOnClickListener {
            startActivity(Intent(this, PairingActivity::class.java))
        }
        tvDeviceId.setOnLongClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Syrex Device ID", settings.deviceId))
            Toast.makeText(this, "Device ID copiado: ${settings.deviceId}", Toast.LENGTH_SHORT).show()
            true
        }

        btnVerTodosPedidos.setOnClickListener {
            actualizarPedidosUI()
            Toast.makeText(this, "Pedidos actualizados", Toast.LENGTH_SHORT).show()
        }

        btnLimparPedidos.setOnClickListener { pedirLimparPedidos() }

        btnCopyLogs.setOnClickListener {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Syrex logs", tvStatus.text))
            Toast.makeText(this, "Logs copiados", Toast.LENGTH_SHORT).show()
        }
        btnShareLogs.setOnClickListener { partilharLogs() }
    }

    /** 3.4 · autorizarDono30min (tirada de dentro de outra função) */
    private fun autorizarDono30min() {
        if (!RemoteSupportHolder.active) {
            appendLog("Inicia a partilha primeiro.")
            return
        }
        // autorizar 30 min — feedback real do envio
        val enviado = RemoteSupportService.authorizeOwner(30)
        appendLog(
            if (enviado) "✓ Dono autorizado por 30 min"
            else "…Autorização guardada; será enviada quando a ligação ao servidor estiver ativa"
        )
    }


    /** 3.4 · alternarPartilhaEcra (tirada de dentro de outra função) */
    private fun alternarPartilhaEcra() {
        if (RemoteSupportHolder.active) {
            RemoteSupportService.stop(this)
            RemoteSupportHolder.projection?.stop()
            RemoteSupportHolder.projection = null
            appendLog("Partilha de ecrã terminada")
        } else {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), 2001)
        }
    }


    // ============================================================
    // NAVEGAÇÃO POR ABAS (animação + FAB contextual)
    // ============================================================

    private fun mostrarAba(aba: Int, comAnimacao: Boolean = true) {
        if (aba == ABA_PEDIDOS) {
            actualizarPedidosUI()
        }
        val anterior = abaAtual
        abaAtual = aba

        contentOperacao.visibility     = if (aba == ABA_OPERACAO)     View.VISIBLE else View.GONE
        contentPedidos.visibility      = if (aba == ABA_PEDIDOS)      View.VISIBLE else View.GONE
        contentEstatisticas.visibility = if (aba == ABA_ESTATISTICAS) View.VISIBLE else View.GONE
        contentSistema.visibility      = if (aba == ABA_SISTEMA)      View.VISIBLE else View.GONE
        contentSaldos.visibility       = if (aba == ABA_SALDOS)       View.VISIBLE else View.GONE
        contentSuporte.visibility      = if (aba == ABA_SUPORTE)      View.VISIBLE else View.GONE
        contentDiagnostico.visibility  = if (aba == ABA_DIAGNOSTICO)  View.VISIBLE else View.GONE

        fabAddSaldo.visibility = if (aba == ABA_OPERACAO) View.VISIBLE else View.GONE

        aplicarCorNav(navOperacao,     aba == ABA_OPERACAO)
        aplicarCorNav(navPedidos,      aba == ABA_PEDIDOS)
        aplicarCorNav(navSistema,      aba == ABA_SISTEMA)
        aplicarCorNav(navSaldos,       aba == ABA_SALDOS)
        // Estatísticas e Diagnóstico abrem pelo Suporte: mantêm a aba Suporte acesa.
        aplicarCorNav(
            navSuporte,
            aba == ABA_SUPORTE || aba == ABA_ESTATISTICAS || aba == ABA_DIAGNOSTICO
        )

        if (comAnimacao && anterior != aba) {
            val visivel: View = when (aba) {
                ABA_OPERACAO     -> contentOperacao
                ABA_PEDIDOS      -> contentPedidos
                ABA_ESTATISTICAS -> contentEstatisticas
                ABA_SALDOS       -> contentSaldos
                ABA_SUPORTE      -> contentSuporte
                ABA_DIAGNOSTICO  -> contentDiagnostico
                else             -> contentSistema
            }
            // v3.0: alpha + translateY, como no protótipo (220 ms).
            visivel.alpha = 0f
            visivel.translationY = 8f * resources.displayMetrics.density
            visivel.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(ANIM_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            // Sem animação (onResume, arranque): estado final sempre visível.
            val visivel: View = when (aba) {
                ABA_OPERACAO     -> contentOperacao
                ABA_PEDIDOS      -> contentPedidos
                ABA_ESTATISTICAS -> contentEstatisticas
                ABA_SALDOS       -> contentSaldos
                ABA_SUPORTE      -> contentSuporte
                ABA_DIAGNOSTICO  -> contentDiagnostico
                else             -> contentSistema
            }
            visivel.alpha = 1f
            visivel.translationY = 0f
        }

        if (aba == ABA_PEDIDOS) actualizarPedidosUI()
        if (aba == ABA_ESTATISTICAS) actualizarEstatisticasAvancadasUI()
        if (aba == ABA_SISTEMA) actualizarSistemaUI()
        if (aba == ABA_SALDOS) actualizarSaldosTabUI()
        if (aba == ABA_DIAGNOSTICO) actualizarDiagnosticoUI()
    }

    private fun aplicarCorNav(tv: TextView, ativa: Boolean) {
        val cor = ContextCompat.getColor(
            this,
            if (ativa) R.color.syrex_primary else R.color.syrex_on_surface_variant
        )
        tv.setTextColor(cor)
        tv.compoundDrawableTintList = ColorStateList.valueOf(cor)
    }

    // ============================================================
    // FAB — Adicionar saldo rápido
    // ============================================================

    private fun abrirDialogSaldoRapido() {
        val view = layoutInflater.inflate(R.layout.dialog_add_saldo, null)
        val spSim = view.findViewById<Spinner>(R.id.fabSpinnerSim)
        val spTipo = view.findViewById<Spinner>(R.id.fabSpinnerTipo)
        val etValor = view.findViewById<EditText>(R.id.fabEtValor)

        val adapterSim = ArrayAdapter.createFromResource(
            this, R.array.sim_opcoes, android.R.layout.simple_spinner_item
        )
        adapterSim.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spSim.adapter = adapterSim

        val adapterTipo = ArrayAdapter.createFromResource(
            this, R.array.tipo_saldo_opcoes, android.R.layout.simple_spinner_item
        )
        adapterTipo.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spTipo.adapter = adapterTipo

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("Adicionar", null)
            .setNegativeButton("Cancelar", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val sim = if (spSim.selectedItemPosition == 1) "2" else "1"
                val tipo = if (spTipo.selectedItemPosition == 1) "MT" else "MB"
                val raw = etValor.text?.toString()?.trim().orEmpty()

                if (raw.isEmpty()) {
                    Toast.makeText(this, "Insere um valor", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                if (tipo == "MT") {
                    val v = raw.replace(",", ".").toFloatOrNull()
                    if (v == null || v < 0f) {
                        Toast.makeText(this, "Valor MT inválido", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    transferEngine.balanceStore().setManualMt(sim, v)
                    appendLog(String.format(Locale.getDefault(), "FAB: SIM%s MT = %.2f", sim, v))
                } else {
                    val v = raw.toIntOrNull()
                    if (v == null || v < 0) {
                        Toast.makeText(this, "Valor MB inválido", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    transferEngine.balanceStore().setManual(sim, v)
                    appendLog("FAB: SIM$sim MB = $v")
                }

                actualizarSaldoUI()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    // ============================================================
    // VÍNCULO
    // ============================================================

    private fun actualizarVinculoUI() {
        val dev = settings.deviceId.ifBlank { "DEV-UNKNOWN" }

        val linhaVinculo: String
        val corVinculo: Int
        if (settings.vinculoAtivo) {
            val tipo = when (settings.vinculoTipo) {
                "fila" -> "Fila"
                "grupo" -> "Grupo"
                else -> settings.vinculoTipo.ifBlank { "—" }
            }
            val alvo = settings.vinculoAlvo.ifBlank { "-" }
            linhaVinculo = "$tipo: $alvo"
            corVinculo = ContextCompat.getColor(this, R.color.syrex_success)
        } else {
            linhaVinculo = "⚠ Sem vínculo · toca para emparelhar"
            corVinculo = ContextCompat.getColor(this, R.color.syrex_warning)
        }

        val texto = "$dev\n$linhaVinculo"
        val span = SpannableString(texto)

        val corPrimary = ContextCompat.getColor(this, R.color.syrex_primary)
        span.setSpan(ForegroundColorSpan(corPrimary), 0, dev.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        span.setSpan(StyleSpan(Typeface.BOLD), 0, dev.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)

        val inicioLinha2 = dev.length + 1
        span.setSpan(
            ForegroundColorSpan(corVinculo),
            inicioLinha2,
            texto.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        tvDeviceId.text = span
    }

    private fun actualizarIconeVoz() {
        btnVoiceToggle.setImageResource(
            if (settings.vozAtiva) R.drawable.ic_voice_on else R.drawable.ic_voice_off
        )
    }

    // ============================================================
    // MOTOR
    // ============================================================

    /**
     * 3.3 · Desligar o motor pára a operação até alguém o voltar a ligar.
     * Ligar é reversível e não pergunta; desligar pergunta sempre.
     */
    private fun confirmarDesligar(accao: () -> Unit) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Desligar o motor?")
            .setMessage("Os pedidos em fila ficam parados até voltares a ligar o motor.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Desligar") { _, _ -> accao() }
            .show()
    }

    private fun toggleMotor() {
        btnMotorToggle.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        btnMotorToggle.isEnabled = false
        btnMotorToggle.postDelayed({ btnMotorToggle.isEnabled = true }, 700L)
        // 3.3 · desligar pede confirmação; ligar não.
        if (ExecutorService.isRunning) confirmarDesligar { desligarMotor() } else ligarMotor()
    }

    private fun ligarMotor() {
        if (!licenseManager.temLicencaValida()) {
            appendLog("Licença inválida — não é possível ligar")
            tts.falar(VoiceEvent.LICENCA_EXPIRADA)
            startActivity(Intent(this, LicencaActivity::class.java))
            return
        }
        if (contador.ambosEsgotados()) {
            appendLog("⚠ Limite diário MB atingido nos SIMs — motor liga para compras/transferências MT")
            tts.falar(VoiceEvent.LIMITE)
        }
        if (!SyrexAccessibilityService.isEnabled()) {
            appendLog("⚠ Acessibilidade OFF — activa antes de ligar o motor")
            tts.falar(VoiceEvent.ACESSIBILIDADE_OFF)
            return
        }

        settings.motorDesde = System.currentTimeMillis()
        settings.motorOn = true
        settings.servicoACorrer = true

        val intent = Intent(this, ExecutorService::class.java).apply {
            action = ExecutorService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)

        appendLog("▶ Motor LIGADO (serviço)")

        Handler(Looper.getMainLooper()).postDelayed({
            actualizarMotorUI()
            actualizarSistemaUI()
        }, 1000)
    }

    private fun desligarMotor() {
        val intent = Intent(this, ExecutorService::class.java).apply {
            action = ExecutorService.ACTION_STOP
        }
        startService(intent)

        settings.motorOn = false
        settings.servicoACorrer = false
        settings.servicoPausado = false

        appendLog("‖Motor DESLIGADO (serviço)")

        Handler(Looper.getMainLooper()).postDelayed({
            actualizarMotorUI()
            actualizarSistemaUI()
        }, 500)
    }

    // ============================================================
    // REFRESH
    // ============================================================

    // ============================================================
    // ABERTURA ANIMADA (v3.0)
    // ============================================================

    /**
     * Camada 3 da abertura: só na primeira criação e só se o utilizador
     * não desligou as animações do sistema. Nunca bloqueia o onCreate.
     */
    private fun correrAbertura(savedInstanceState: Bundle?) {
        val overlay = findViewById<View>(R.id.splashOverlay) ?: return
        if (savedInstanceState != null || animacoesDesligadas()) {
            overlay.visibility = View.GONE
            return
        }
        val logo = findViewById<View>(R.id.splashLogo)
        val ring = findViewById<com.meganet.syrex.ui.views.RingProgressView>(R.id.splashRing)
        val word = findViewById<View>(R.id.splashWord)
        val sub = findViewById<View>(R.id.splashSub)
        val root = findViewById<View>(R.id.appRoot)

        root.alpha = 0f
        root.translationY = 10f * resources.displayMetrics.density
        root.scaleX = 0.99f
        root.scaleY = 0.99f

        ring.setProgresso(1f, animar = true)

        logo.animate().alpha(1f).scaleX(1.06f).scaleY(1.06f)
            .setStartDelay(60).setDuration(320)
            .setInterpolator(DecelerateInterpolator()).start()

        ring.animate().alpha(1f)
            .setStartDelay(60).setDuration(460)
            .setInterpolator(DecelerateInterpolator()).start()

        word.animate().alpha(1f).translationY(0f)
            .setStartDelay(180).setDuration(280)
            .setInterpolator(DecelerateInterpolator()).start()

        sub.animate().alpha(1f)
            .setStartDelay(320).setDuration(240).start()

        overlay.animate().alpha(0f)
            .setStartDelay(520).setDuration(260)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                overlay.visibility = View.GONE
                root.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(240)
                    .setInterpolator(DecelerateInterpolator()).start()
            }.start()
    }

    private fun animacoesDesligadas(): Boolean = try {
        Settings.Global.getFloat(
            contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
    } catch (e: Exception) {
        false
    }

    private fun iniciarRefreshUI() {
        uiRefreshJob?.cancel()
        uiRefreshJob = lifecycleScope.launch {
            while (isActive) {
                if (settings.resetContadoresDiarioSeNecessario()) {
                    appendLog("Novo dia — contadores SIM1/SIM2 resetados automaticamente")
                }

                actualizarSaldoUI()
                actualizarSimStatusUI()
                actualizarMotorUI()
                actualizarStatsUI()
                actualizarOnlineUI()
                actualizarUltimaOperacaoUI()
                actualizarBotSyncUI()
                actualizarAlertasHomeUI()
                actualizarInicio24hUI()
                actualizarSistemaUI()
                if (abaAtual == ABA_SALDOS) actualizarSaldosTabUI()
                if (abaAtual == ABA_DIAGNOSTICO) actualizarDiagnosticoUI()
                // Licença bloqueada a meio da operação → ecrã de bloqueio.
                if (licenseManager.motivoBloqueio() != null && !LicencaBloqueadaActivity.isAtivo) {
                    startActivity(Intent(this@MainActivity, LicencaBloqueadaActivity::class.java))
                }
                delay(2000)
            }
        }
    }

    private fun actualizarTudo() {
        actualizarMotorUI()
        actualizarSaldoUI()
        actualizarSimStatusUI()
        actualizarStatsUI()
        actualizarPedidosUI()
        actualizarIconeVoz()
        actualizarOnlineUI()
        actualizarUltimaOperacaoUI()
        actualizarBotSyncUI()
        actualizarAlertasHomeUI()
        actualizarInicio24hUI()
        actualizarSistemaUI()
        actualizarSuporteUI()
    }

    // ============================================================
    // 3.2 · L4 — últimas 24 horas + pedidos recentes (Início)
    // ============================================================

    /** 3.3 · prova do envio em memória: garante que o detalhe aberto logo após
     *  o fim do USSD mostra a resposta e o saldo, mesmo antes de o store gravar. */
    private val provaDoEnvio =
        java.util.concurrent.ConcurrentHashMap<String, Triple<Int?, Int?, String>>()

    /** 3.3 · reconhece as linhas do registo que já têm hora */
    private val kRegexHora = Regex("^\\d{2}:\\d{2}:\\d{2}")

    private var assinatura24h = ""
    private var assinaturaRecentes = ""

    /**
     * Fita de 24 h: uma barra por hora, contada do PedidoStore.
     * Hora com ERRO, LIMITE ou INDETERMINADO fica âmbar. Sem pedidos → barras cinzentas.
     * Nada é inventado: sem histórico, o eixo mostra as horas reais da janela.
     */
    private fun actualizarInicio24hUI() {
        val agora = System.currentTimeMillis()
        val janela = 24 * 60 * 60 * 1000L
        val inicio = agora - janela

        val todos = try { pedidos.todos() } catch (_: Exception) { emptyList() }

        val contagens = IntArray(24)
        val falhas = HashSet<Int>()
        todos.forEach { p ->
            val t = p.criadoEm
            if (t in inicio..agora) {
                val idx = (((t - inicio) * 24) / janela).toInt().coerceIn(0, 23)
                contagens[idx] += 1
                if (p.status == Pedido.Status.ERRO ||
                    p.status == Pedido.Status.LIMITE ||
                    p.status == Pedido.Status.INDETERMINADO
                ) falhas.add(idx)
            }
        }

        // 3.3 · sem envios nas últimas 24 h não se desenham 24 tocos cinzentos
        // (parece avaria). Diz-se o que é, com todas as letras.
        val houveEnvios = contagens.any { it > 0 }
        findViewById<TextView>(R.id.tv24hVazio)?.visibility =
            if (houveEnvios) View.GONE else View.VISIBLE
        findViewById<com.meganet.syrex.ui.views.RibbonView>(R.id.homeRibbon)?.visibility =
            if (houveEnvios) View.VISIBLE else View.GONE

        val assinatura = contagens.joinToString(",") + "/" + falhas.sorted().joinToString(",")
        if (houveEnvios && assinatura != assinatura24h) {
            assinatura24h = assinatura
            findViewById<com.meganet.syrex.ui.views.RibbonView>(R.id.homeRibbon)
                ?.setDados(contagens.toList(), falhas, animar = true)
        }

        val eixos = listOf(R.id.homeEixo0, R.id.homeEixo1, R.id.homeEixo2, R.id.homeEixo3)
        eixos.forEachIndexed { i, id ->
            findViewById<TextView>(id)?.text = Formatters.hora(inicio + i * 6 * 3_600_000L)
        }

        // Pedidos recentes: as mesmas linhas da aba Pedidos, só as 3 primeiras.
        val recentes = todos.take(3)
        val vazio = findViewById<TextView>(R.id.tvRecentesVazio)
        vazio?.visibility = if (recentes.isEmpty()) View.VISIBLE else View.GONE

        val assinaturaRec = recentes.joinToString("|") { "${it.ref}:${it.status}:${it.tentativa}:${it.concluidoEm}" }
        if (assinaturaRec != assinaturaRecentes) {
            assinaturaRecentes = assinaturaRec
            val box = findViewById<LinearLayout>(R.id.boxRecentesHome) ?: return
            box.removeAllViews()
            recentes.forEach { p ->
                val linha = pedidoAdapter.linhaPara(box, p)
                linha.setOnClickListener { mostrarDetalhePedido(p) }
                box.addView(linha)
            }
        }
    }

    private fun actualizarMotorUI() {
        val ativo = ExecutorService.isRunning

        if (ativo) {
            tvMotorStatus.text = "● ACTIVO"
            tvMotorStatus.setTextColor(ContextCompat.getColor(this, R.color.syrex_success))
            btnMotorToggle.text = "DESLIGAR"
            btnMotorToggle.setBackgroundColor(ContextCompat.getColor(this, R.color.syrex_error))
        } else {
            tvMotorStatus.text = "● INACTIVO"
            tvMotorStatus.setTextColor(ContextCompat.getColor(this, R.color.syrex_error))
            btnMotorToggle.text = "LIGAR"
            btnMotorToggle.setBackgroundColor(ContextCompat.getColor(this, R.color.syrex_success))
        }

        // 3.2 · anel do motor + o que est\u00e1 a fazer agora
        val passoMotor = ExecutorService.estadoAtual
        val ocupado = ativo && !passoMotor.equals("LIVRE", ignoreCase = true)
        findViewById<com.meganet.syrex.ui.views.RingProgressView>(R.id.motorRing)?.let { anel ->
            // 3.3 · o anel comunica ESTADO, não percentagem.
            // A processar = cheio e a animar. À escuta = cheio e parado.
            // Motor parado = sem arco. Nunca um valor inventado como 0,25.
            anel.setProgresso(
                when {
                    !ativo -> 0f
                    else -> 1f
                },
                animar = ocupado
            )
            anel.setCorArco(
                ContextCompat.getColor(
                    this,
                    when {
                        !ativo -> R.color.syrex3_s3
                        ocupado -> R.color.syrex3_amber
                        else -> R.color.syrex3_mint
                    }
                )
            )
            // 3.3 · o "●" já está no tvMotorStatus; o anel diz o estado em palavra.
            anel.setTextoCentral(if (ativo) "ligado" else "—")
        }
        findViewById<TextView>(R.id.tvMotorTexto)?.text = when {
            !ativo -> "parado"
            ocupado -> "a processar"
            else -> "à escuta"
        }
        findViewById<TextView>(R.id.tvMotorRef)?.text = if (!ativo) {
            "motor desligado"
        } else {
            val ref = ExecutorService.refAtual
            if (ref.isNotBlank()) "$ref · $passoMotor" else "$passoMotor · sem pedido em curso"
        }

        val since = settings.motorDesde
        if (since > 0 && ativo) {
            val hora = Formatters.hora(since)
            tvMotorSince.text = "Desde $hora (${Formatters.duracao(since)})"
        } else {
            tvMotorSince.text = "—"
        }

        btnResetContadores.visibility = if (contador.ambosEsgotados()) View.VISIBLE else View.GONE

        findViewById<MaterialCardView>(R.id.cardMotor)?.let { card ->
            val acessOn = SyrexAccessibilityService.isEnabled()
            val pausado = settings.servicoPausado || settings.pausaOperacional
            val corBorda = when {
                !ativo -> R.color.syrex_error
                !NetworkGate.isOnline || !acessOn || pausado -> R.color.syrex_warning
                else -> R.color.syrex_success
            }
            card.strokeColor = ContextCompat.getColor(this, corBorda)
        }
    }

    private fun actualizarSaldoUI() {
        val store = transferEngine.balanceStore()
        val b1 = store.get("1")
        val b2 = store.get("2")

        tvSim1Mb.text = Formatters.mb(b1.mb)
        tvSim2Mb.text = Formatters.mb(b2.mb)
        tvSim1Mb.setTextColor(corSaldoMb(b1.mb))
        tvSim2Mb.setTextColor(corSaldoMb(b2.mb))

        tvSim1Mt.text = formatarMt(b1.mt)
        tvSim2Mt.text = formatarMt(b2.mt)

        tvSim1Count.text = "${contador.countSim1()}/${contador.limiteSim1()}"
        tvSim1Age.text = Formatters.idade(b1.updatedAt)
        dotSim1.setBackgroundColor(corIdade(b1.updatedAt))

        tvSim2Count.text = "${contador.countSim2()}/${contador.limiteSim2()}"
        tvSim2Age.text = Formatters.idade(b2.updatedAt)
        dotSim2.setBackgroundColor(corIdade(b2.updatedAt))

        tvSim1Credito.visibility = if (b1.mt != null && b1.mt > 0f) View.VISIBLE else View.GONE
        tvSim2Credito.visibility = if (b2.mt != null && b2.mt > 0f) View.VISIBLE else View.GONE

        atualizarHeroUI()
    }

    /**
     * v3.0 · cartão principal do Início. Todos os valores vêm do store real:
     * SimBalanceStore (MB, MT, idade) e ContadorStore (envios/limite).
     * Sem leitura recente → âmbar "sem leitura"; nada é inventado.
     */
    private fun atualizarHeroUI() {
        val b = transferEngine.balanceStore().get(heroSimAtual.toString())

        val emGb = b.mb != null && b.mb!! >= 1024
        tvHeroSaldo.text = if (emGb) {
            String.format(Locale.getDefault(), "%.2f", b.mb!! / 1024f)
        } else {
            Formatters.mb(b.mb)
        }
        tvHeroUnidade.text = if (emGb) "GB" else "MB"
        // Saldo baixo: a mesma cor de aviso dos cartões de SIM.
        tvHeroSaldo.setTextColor(
            if (b.mb == null) ContextCompat.getColor(this, R.color.syrex3_tx2)
            else corSaldoMb(b.mb)
        )

        val antigo = b.updatedAt <= 0L ||
            System.currentTimeMillis() - b.updatedAt > 10 * 60_000
        tvHeroIdade.text = if (b.updatedAt <= 0L) "sem leitura" else "lido ${Formatters.idade(b.updatedAt)}"
        tvHeroIdade.setTextColor(
            ContextCompat.getColor(
                this,
                if (antigo) R.color.syrex3_amber else R.color.syrex3_tx3
            )
        )

        tvHeroSimPill.text = "SIM $heroSimAtual · activo"

        val envios = if (heroSimAtual == 1) contador.countSim1() else contador.countSim2()
        val limite = if (heroSimAtual == 1) contador.limiteSim1() else contador.limiteSim2()
        tvHeroEnvios.text = "$envios/$limite"
        tvHeroCredito.text = formatarMt(b.mt)

        // Sem histórico de saldo: esconde a faixa vazia (estado vazio honesto).
        val pontosHero = if (b.mb != null) listOf(b.mb!!.toFloat()) else emptyList()
        heroSpark.setPontos(pontosHero)
        heroSpark.visibility = if (pontosHero.size < 2) View.GONE else View.VISIBLE

        heroSimDot1.setBackgroundColor(
            ContextCompat.getColor(
                this,
                if (heroSimAtual == 1) R.color.syrex3_mint else R.color.syrex3_s4
            )
        )
        heroSimDot2.setBackgroundColor(
            ContextCompat.getColor(
                this,
                if (heroSimAtual == 2) R.color.syrex3_mint else R.color.syrex3_s4
            )
        )
    }

    private fun formatarMt(mt: Float?): String {
        if (mt == null) return "— MT"
        return String.format(Locale.getDefault(), "%.2f MT", mt)
    }

    private fun corIdade(ts: Long): Int {
        if (ts <= 0) return ContextCompat.getColor(this, R.color.syrex_offline)
        val d = System.currentTimeMillis() - ts
        return when {
            d < 10 * 60_000 -> ContextCompat.getColor(this, R.color.syrex_success)
            d < 60 * 60_000 -> ContextCompat.getColor(this, R.color.syrex_warning)
            else -> ContextCompat.getColor(this, R.color.syrex_error)
        }
    }

    private fun actualizarStatsUI() {
        tvTotalMb.text = Formatters.mb(stats.totalMb()).removeSuffix(" MB")
        tvPedidosCount.text = "${stats.ok()} / ${stats.pedidos()}"
        tvOkCount.text = stats.ok().toString()
        tvFailCount.text = stats.falhas().toString()

        val pct = stats.percentagemLimite(contador)
        progressLimit.progress = pct
        val restantes = stats.transferenciasRestantes(contador)
        val store = transferEngine.balanceStore()
        val stockMb = (store.get("1").mb ?: 0) + (store.get("2").mb ?: 0)
        val stockTxt = if (stockMb > 0) {
            Formatters.gb(stockMb)
        } else ""
        tvLimitRemaining.text = "Restam: $restantes envios ($pct%)$stockTxt"

        actualizarEstatisticasAvancadasUI()
    }

    private fun corSaldoMb(mb: Int?): Int {
        val corRes = when {
            mb == null -> R.color.syrex_on_surface_variant
            mb >= 1000 -> R.color.syrex_primary
            mb >= 500 -> R.color.syrex_warning
            else -> R.color.syrex_error
        }
        return ContextCompat.getColor(this, corRes)
    }

    // ============================================================
    // PEDIDOS
    // ============================================================

    /**
     * v2.1: início do dia (00:00 local). "Hoje" passa a ser dia do calendário,
     * não "últimas 24h" — mais intuitivo e consistente entre utilizadores.
     */
    private fun inicioDoDia(offsetDias: Int = 0): Long {
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.DAY_OF_YEAR, -offsetDias)
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun actualizarPedidosUI() {
        val todos = pedidos.todos()
        val limite = when (filtroPedido) {
            FILTRO_HOJE   -> inicioDoDia()                    // desde 00:00 hoje
            FILTRO_SEMANA -> inicioDoDia(offsetDias = 6)      // últimos 7 dias (inclui hoje)
            FILTRO_MES    -> inicioDoDia(offsetDias = 29)     // últimos 30 dias (inclui hoje)
            else          -> 0L
        }
        val listaHistorico = if (limite == 0L) todos else todos.filter { it.criadoEm >= limite }
        val listaPeriodo = pedidosDaFilaLocal() + listaHistorico

        actualizarResumoPedidosUI(listaPeriodo)

        val porEstado = when (filtroStatusPedido) {
            STATUS_OK -> listaPeriodo.filter { it.status == Pedido.Status.OK }
            STATUS_ERRO -> listaPeriodo.filter {
                it.status == Pedido.Status.ERRO || it.status == Pedido.Status.LIMITE
            }
            STATUS_INDET -> listaPeriodo.filter { it.status == Pedido.Status.INDETERMINADO }
            STATUS_FILA -> listaPeriodo.filter {
                it.status == Pedido.Status.PENDENTE ||
                it.status == Pedido.Status.RESERVADO ||
                it.status == Pedido.Status.INICIANDO ||
                it.status == Pedido.Status.PROCESSANDO ||
                it.status == Pedido.Status.AGUARDA_CREDITO ||
                it.status == Pedido.Status.AGUARDA_LIMITE
            }
            else -> listaPeriodo
        }

        val q = pesquisaPedidosTexto.lowercase()
        val lista = if (q.isBlank()) {
            porEstado
        } else {
            porEstado.filter { p ->
                p.numero.lowercase().contains(q) ||
                p.ref.lowercase().contains(q) ||
                p.motivo.lowercase().contains(q) ||
                p.erroTexto.lowercase().contains(q) ||
                com.meganet.syrex.util.ErrorTranslator.resumoCurto(p).lowercase().contains(q) ||
                p.mb.toString().contains(q)
            }
        }

        if (lista.isEmpty()) {
            rvPedidos.visibility = View.GONE
            tvPedidosList.visibility = View.VISIBLE
            tvPedidosList.text = when {
                q.isNotBlank() -> "Nenhum pedido encontrado para '$pesquisaPedidosTexto'"
                filtroStatusPedido != STATUS_TODOS -> "Nenhum pedido com este estado neste período"
                filtroPedido == FILTRO_HOJE -> "(sem pedidos hoje)"
                filtroPedido == FILTRO_SEMANA -> "(sem pedidos nos últimos 7 dias)"
                filtroPedido == FILTRO_MES -> "(sem pedidos nos últimos 30 dias)"
                else -> "(sem pedidos)"
            }
        } else {
            rvPedidos.visibility = View.VISIBLE
            tvPedidosList.visibility = View.GONE
            pedidoAdapter.submit(lista)
        }
    }

    private fun actualizarResumoPedidosUI(lista: List<Pedido>) {
        val tv = tvResumoPedidos ?: return
        val total = lista.size
        if (total == 0) {
            tv.text = "Sem envios neste período"
            return
        }
        val ok = lista.count { it.status == Pedido.Status.OK }
        val erros = lista.count { it.status == Pedido.Status.ERRO || it.status == Pedido.Status.LIMITE }
        val indet = lista.count { it.status == Pedido.Status.INDETERMINADO }
        val finalizados = ok + erros + indet
        val taxa = if (finalizados > 0) (ok * 100 / finalizados) else 100
        val mbTotal = lista.filter { it.status == Pedido.Status.OK && it.tipoPacote == TipoPacote.DIARIO }.sumOf { it.mb }
        val volTxt = if (mbTotal >= 1024) {
            Formatters.gb(mbTotal)
        } else {
            "${Formatters.mb(mbTotal)} MB"
        }
        val duracoes = lista.mapNotNull { p ->
            if (p.status == Pedido.Status.OK && p.concluidoEm > p.criadoEm && (p.concluidoEm - p.criadoEm) < 180_000L) {
                (p.concluidoEm - p.criadoEm) / 1000.0
            } else null
        }
        val mediaTxt = if (duracoes.isNotEmpty()) {
            " · " + Formatters.seg(duracoes.average())
        } else ""
        val indetTxt = if (indet > 0) " · ? $indet" else ""
        tv.text = "$total envios · ✓ $ok ($taxa%) · ✕ $erros$indetTxt · $volTxt$mediaTxt"
    }

    private fun pedirLimparPedidos() {
        val total = pedidos.todos().size
        if (total == 0) {
            Toast.makeText(this, "Não há pedidos para limpar", Toast.LENGTH_SHORT).show()
            return
        }

        // 3.3 · apagar a prova de envio não pode ser um toque a mais. Exige escrever APAGAR.
        val campoApagar = android.widget.EditText(this).apply {
            hint = "escreve APAGAR"
            setSingleLine(true)
            setPadding(56, 36, 56, 36)
        }
        val caixaApagar = android.widget.FrameLayout(this).apply { addView(campoApagar) }

        AlertDialog.Builder(this)
            .setTitle("Limpar pedidos")
            .setMessage("Vais apagar $total pedido(s) do histórico.\n\nEsta acção não pode ser desfeita: escreve APAGAR para confirmar.")
            .setView(caixaApagar)
            .setPositiveButton("Limpar") { _, _ ->
                if (!campoApagar.text.toString().trim().equals("APAGAR", ignoreCase = true)) {
                    Toast.makeText(this, "Não apagado: faltou escrever APAGAR", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                pedidos.limpar()
                pedidoAdapter.submit(emptyList())
                actualizarPedidosUI()
                actualizarUltimaOperacaoUI()
                appendLog("$total pedido(s) apagados do histórico")
                Toast.makeText(this, "Histórico limpo", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun mostrarDetalhePedido(p: Pedido) {
        val view = layoutInflater.inflate(R.layout.dialog_pedido_detalhe, null)

        val dlgCardIcone       = view.findViewById<MaterialCardView>(R.id.dlgCardIcone)
        val dlgIcone           = view.findViewById<TextView>(R.id.dlgIcone)
        val dlgRef             = view.findViewById<TextView>(R.id.dlgRef)
        val dlgCardBadge       = view.findViewById<MaterialCardView>(R.id.dlgCardBadge)
        val dlgBadge           = view.findViewById<TextView>(R.id.dlgBadge)
        val dlgDescricao       = view.findViewById<TextView>(R.id.dlgDescricao)
        val dlgSim             = view.findViewById<TextView>(R.id.dlgSim)
        val dlgNumero          = view.findViewById<TextView>(R.id.dlgNumero)
        val dlgVolume          = view.findViewById<TextView>(R.id.dlgVolume)
        val dlgLinhaPreco      = view.findViewById<LinearLayout>(R.id.dlgLinhaPreco)
        val dlgPreco           = view.findViewById<TextView>(R.id.dlgPreco)
        val dlgCriadoEm          = view.findViewById<TextView>(R.id.dlgCriadoEm)
        val dlgLinhaConcluido    = view.findViewById<LinearLayout>(R.id.dlgLinhaConcluido)
        val dlgConcluidoEm       = view.findViewById<TextView>(R.id.dlgConcluidoEm)
        val dlgLinhaDuracao      = view.findViewById<LinearLayout>(R.id.dlgLinhaDuracao)
        val dlgDuracao           = view.findViewById<TextView>(R.id.dlgDuracao)
        val dlgTentativa         = view.findViewById<TextView>(R.id.dlgTentativa)
        val boxDiagnostico       = view.findViewById<MaterialCardView>(R.id.boxDiagnostico)
        val dlgDiagTitulo        = view.findViewById<TextView>(R.id.dlgDiagTitulo)
        val dlgDiagDetalhe       = view.findViewById<TextView>(R.id.dlgDiagDetalhe)
        val dlgDiagSugestao      = view.findViewById<TextView>(R.id.dlgDiagSugestao)
        val dlgMotivo            = view.findViewById<TextView>(R.id.dlgMotivo)
        val boxRespostaOperadora = view.findViewById<LinearLayout>(R.id.boxRespostaOperadora)
        val dlgRespostaOperadora = view.findViewById<TextView>(R.id.dlgRespostaOperadora)
        val btnDlgCopiar         = view.findViewById<MaterialButton>(R.id.btnDlgCopiar)
        val btnDlgTimeline       = view.findViewById<MaterialButton>(R.id.btnDlgTimeline)
        val btnDlgConfirmar      = view.findViewById<MaterialButton>(R.id.btnDlgConfirmarEntregue)
        val btnDlgRemover        = view.findViewById<MaterialButton>(R.id.btnDlgRemover)

        dlgRef.text = p.ref

        val (icone, texto, corRes) = when (p.status) {
            Pedido.Status.OK -> Triple("✓", "Sucesso", R.color.syrex_success)
            Pedido.Status.ERRO -> Triple("✕", "Falha", R.color.syrex_error)
            Pedido.Status.LIMITE -> Triple("⚠", "Limite", R.color.syrex_warning)
            Pedido.Status.AGUARDA_CREDITO -> Triple("$", "Aguarda crédito", R.color.syrex_warning)
            Pedido.Status.AGUARDA_LIMITE -> Triple("‖", "Aguarda limite", R.color.syrex_warning)
            Pedido.Status.INDETERMINADO -> Triple("?", "Indeterminado", R.color.syrex_warning)
            Pedido.Status.PENDENTE -> Triple("◔", "Na fila", R.color.syrex_info)
            Pedido.Status.RESERVADO,
            Pedido.Status.INICIANDO,
            Pedido.Status.PROCESSANDO ->
                Triple("»", "A enviar", R.color.syrex_accent)
        }

        val cor = ContextCompat.getColor(this, corRes)
        val fundo = ColorUtils.setAlphaComponent(cor, 40)

        dlgIcone.text = icone
        dlgIcone.setTextColor(cor)
        dlgCardIcone.setCardBackgroundColor(fundo)

        dlgBadge.text = texto
        dlgBadge.setTextColor(cor)
        dlgCardBadge.setCardBackgroundColor(fundo)

        dlgDescricao.text = when (p.tipoPacote) {
            TipoPacote.DIARIO -> "Transferência de ${Formatters.mb(p.mb)} MB"
            TipoPacote.SEMANAL -> "Pacote semanal · ${p.precoMT} MT"
            TipoPacote.MENSAL -> "Pacote mensal · ${p.precoMT} MT"
            TipoPacote.TRANSFER_MT -> "Transferência de ${p.mb} MT"
        }

        dlgSim.text = "SIM ${p.sim}"
        dlgNumero.text = Formatters.numeroCompleto(p.numero)
        dlgVolume.text = if (p.tipoPacote == TipoPacote.TRANSFER_MT) "${p.mb} MT" else "${Formatters.mb(p.mb)} MB"

        if (p.precoMT > 0 && p.tipoPacote != TipoPacote.DIARIO) {
            dlgLinhaPreco.visibility = View.VISIBLE
            dlgPreco.text = "${p.precoMT} MT"
        } else {
            dlgLinhaPreco.visibility = View.GONE
        }

        dlgCriadoEm.text = Formatters.horaComSegundos(p.criadoEm)

        if (p.concluidoEm > 0) {
            dlgLinhaConcluido.visibility = View.VISIBLE
            dlgConcluidoEm.text = Formatters.horaComSegundos(p.concluidoEm)
        } else {
            dlgLinhaConcluido.visibility = View.GONE
        }

        val duracao = com.meganet.syrex.util.ErrorTranslator.formatarDuracao(p.criadoEm, p.concluidoEm)
        if (duracao.isNotBlank()) {
            dlgLinhaDuracao.visibility = View.VISIBLE
            dlgDuracao.text = duracao
        } else {
            dlgLinhaDuracao.visibility = View.GONE
        }

        dlgTentativa.text = maxOf(p.tentativa, p.tentativas, 1).toString()

        // 3.2 · L2 — prova do envio: ref, carimbo de tempo e resultado, sem inventar.
        view.findViewById<TextView>(R.id.dlgProvaRef).text = p.ref
        view.findViewById<TextView>(R.id.dlgProvaHora).text = buildString {
            append(Formatters.horaComSegundos(p.criadoEm))
            if (p.concluidoEm > 0) append(" → ").append(Formatters.horaComSegundos(p.concluidoEm))
            if (duracao.isNotBlank()) append(" · ").append(duracao)
        }
        view.findViewById<TextView>(R.id.dlgProvaResultado).apply {
            text = "$texto · tentativa ${maxOf(p.tentativa, p.tentativas, 1)}"
            setTextColor(cor)
        }

        // 3.3 · a prova: o texto literal da operadora e o que o saldo fez.
        // Nada é inventado: sem registo fica "—".
        var textoProva = listOf(p.respostaOperadora, p.erroTexto, p.ultimoTextoEcra, p.motivo)
            .firstOrNull { it.isNotBlank() }
            ?.take(240)
            ?: "—"

        var saldoProva = when {
            p.saldoAntesMb != null && p.saldoDepoisMb != null ->
                Formatters.mb(p.saldoAntesMb) + " → " + Formatters.mb(p.saldoDepoisMb)
            p.saldoAntesMb != null -> Formatters.mb(p.saldoAntesMb) + " → sem leitura"
            else -> "—"
        }

        // 3.3 · se o envio acabou de terminar, o mapa em memória é mais fresco que o store.
        // Só entra quando o registo gravado não tem nada — nunca sobrepõe a prova real.
        provaDoEnvio.remove(p.ref)?.let { (antes, depois, texto) ->
            if (textoProva == "—" && texto.isNotBlank()) textoProva = texto.take(240)
            if (saldoProva == "—" && antes != null) {
                saldoProva = Formatters.mb(antes) + " → " +
                    (depois?.let { Formatters.mb(it) } ?: "sem leitura")
            }
        }

        view.findViewById<TextView>(R.id.dlgProvaResposta)?.text = textoProva
        view.findViewById<TextView>(R.id.dlgProvaSaldo)?.text = saldoProva

        val ehProblema = p.status == Pedido.Status.ERRO ||
            p.status == Pedido.Status.INDETERMINADO ||
            p.status == Pedido.Status.LIMITE
        if (ehProblema) {
            val trad = com.meganet.syrex.util.ErrorTranslator.traduzir(p)
            boxDiagnostico.visibility = View.VISIBLE
            boxDiagnostico.strokeColor = cor
            dlgDiagTitulo.text = trad.titulo
            dlgDiagTitulo.setTextColor(cor)
            dlgDiagDetalhe.text = trad.detalhe
            if (!trad.sugestao.isNullOrBlank()) {
                dlgDiagSugestao.visibility = View.VISIBLE
                dlgDiagSugestao.text = "${trad.sugestao}"
            } else {
                dlgDiagSugestao.visibility = View.GONE
            }
            val codigoRaw = p.motivo.ifBlank { p.ultimoMotivo }
            if (codigoRaw.isNotBlank()) {
                dlgMotivo.visibility = View.VISIBLE
                val passoSuffix = if (p.passoOndeFalhou > 0) " · passo ${p.passoOndeFalhou}" else ""
                dlgMotivo.text = "Código técnico: $codigoRaw$passoSuffix"
            } else {
                dlgMotivo.visibility = View.GONE
            }
        } else if (p.motivo.isNotBlank()) {
            boxDiagnostico.visibility = View.VISIBLE
            boxDiagnostico.strokeColor = ContextCompat.getColor(this, R.color.syrex_divider)
            dlgDiagTitulo.text = "Nota do envio"
            dlgDiagTitulo.setTextColor(cor)
            dlgDiagDetalhe.text = com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(p.motivo)
            dlgDiagSugestao.visibility = View.GONE
            dlgMotivo.visibility = View.GONE
        } else {
            boxDiagnostico.visibility = View.GONE
        }

        val respostaUssd = p.ultimoTextoEcra.ifBlank { p.erroTexto }.trim()
        if (respostaUssd.isNotBlank()) {
            boxRespostaOperadora.visibility = View.VISIBLE
            dlgRespostaOperadora.text = respostaUssd.take(400)
        } else {
            boxRespostaOperadora.visibility = View.GONE
        }

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setPositiveButton("Fechar", null)
            .create()

        btnDlgCopiar.setOnClickListener {
            val resumo = buildString {
                appendLine("Syrex · $texto")
                appendLine("Ref: ${p.ref}")
                appendLine("Cliente: ${Formatters.numeroCompleto(p.numero)}")
                appendLine("Envio: ${dlgDescricao.text} (SIM ${p.sim})")
                appendLine("Hora: ${Formatters.horaComSegundos(p.criadoEm)}" + if (duracao.isNotBlank()) " · Duração: $duracao" else "")
                if (ehProblema) {
                    val trad = com.meganet.syrex.util.ErrorTranslator.traduzir(p)
                    appendLine("Diagnóstico: ${trad.titulo}")
                }
                if (respostaUssd.isNotBlank()) {
                    appendLine("Operadora: ${respostaUssd.take(180)}")
                }
            }
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("Syrex ${p.ref}", resumo))
            Toast.makeText(this, "Resumo copiado", Toast.LENGTH_SHORT).show()
        }

        btnDlgTimeline.setOnClickListener {
            dialog.dismiss()
            val i = Intent(this, TimelineActivity::class.java)
            i.putExtra(TimelineActivity.EXTRA_REF, p.ref)
            startActivity(i)
        }

        if (p.status == Pedido.Status.INDETERMINADO) {
            btnDlgConfirmar.visibility = View.VISIBLE
            btnDlgConfirmar.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Confirmar entrega")
                    .setMessage("Confirmas que os ${Formatters.mb(p.mb)} MB foram entregues a ${Formatters.numeroCompleto(p.numero)}?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Confirmar OK") { _, _ ->
                        pedidos.confirmarIndeterminadoManual(p.ref)
                        dialog.dismiss()
                        actualizarPedidosUI()
                        actualizarUltimaOperacaoUI()
                        Toast.makeText(this, "Pedido marcado como OK", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        } else {
            btnDlgConfirmar.visibility = View.GONE
        }

        // REMOVER_PEDIDO_V1 — pedidos em espera podem ser removidos de vez.
        val podeRemover = p.status == Pedido.Status.AGUARDA_CREDITO ||
            p.status == Pedido.Status.AGUARDA_LIMITE ||
            p.status == Pedido.Status.PENDENTE
        if (podeRemover) {
            btnDlgRemover.visibility = View.VISIBLE
            btnDlgRemover.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Remover pedido")
                    .setMessage(
                        "Remover ${Formatters.mb(p.mb)} MB para ${Formatters.numeroCompleto(p.numero)}?\n\n" +
                            "Sai da fila e não volta a ser processado quando o saldo/crédito chegar."
                    )
                    .setNegativeButton("Manter", null)
                    .setPositiveButton("Remover") { _, _ ->
                        filaLocal.remover(p.ref)
                        pedidos.removerPedido(p.ref)
                        com.meganet.syrex.util.CallbackQueue.remover(p.ref)
                        dialog.dismiss()
                        actualizarPedidosUI()
                        actualizarUltimaOperacaoUI()
                        Toast.makeText(this, "Pedido removido", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        } else {
            btnDlgRemover.visibility = View.GONE
        }

        dialog.show()
    }

    // ============================================================
    // ONLINE + ÚLTIMA OPERAÇÃO
    // ============================================================

    private fun actualizarOnlineUI() {
        val online = NetworkGate.isOnline
        val cor = ContextCompat.getColor(
            this,
            if (online) R.color.syrex_success else R.color.syrex_error
        )
        tvOnlineStatus.text = if (online) "Online" else "Offline"
        tvOnlineStatus.setTextColor(cor)
        dotOnline.setBackgroundColor(cor)

        // v3.4 — pulse subtil quando online (indica app "viva")
        if (online) {
            if (pulseAnimator?.isRunning != true) {
                pulseAnimator = android.animation.ObjectAnimator.ofFloat(
                    dotOnline, "alpha", 1f, 0.4f
                ).apply {
                    duration = 1200L
                    repeatCount = android.animation.ObjectAnimator.INFINITE
                    repeatMode = android.animation.ObjectAnimator.REVERSE
                    start()
                }
            }
        } else {
            pulseAnimator?.cancel()
            pulseAnimator = null
            dotOnline.alpha = 1f
        }
    }

    private fun actualizarUltimaOperacaoUI() {
        val ultimo = pedidos.ultimos(1).firstOrNull()
        tvUltimaOperacao.text = if (ultimo == null) {
            "Sem operações recentes"
        } else {
            val (icone, estado) = when (ultimo.status) {
                Pedido.Status.OK -> "✓" to "Sucesso"
                Pedido.Status.ERRO -> "✕" to "Falha"
                Pedido.Status.LIMITE -> "⚠" to "Limite"
                Pedido.Status.AGUARDA_CREDITO -> "$" to "Aguarda crédito"
                Pedido.Status.INDETERMINADO -> "?" to "Indeterminado"
                Pedido.Status.RESERVADO -> "◔" to "Reservado"
                Pedido.Status.INICIANDO -> "»" to "A iniciar"
                Pedido.Status.PROCESSANDO -> "»" to "A enviar"
                else -> "◔" to ultimo.status.name
            }
            val dur = com.meganet.syrex.util.ErrorTranslator.formatarDuracao(ultimo.criadoEm, ultimo.concluidoEm)
            val durPart = if (dur.isNotBlank()) " · $dur" else ""
            val numCurto = Formatters.numeroLocal(ultimo.numero)
            val linha1 = "$icone $estado · ${Formatters.mb(ultimo.mb)} MB · SIM ${ultimo.sim} · $numCurto"
            val linha2 = "${Formatters.hora(ultimo.criadoEm)}$durPart · ${Formatters.idade(ultimo.criadoEm)}" + " · toq. p/ detalhe"
            "$linha1\n$linha2"
        }
    }

    // ============================================================
    // ============================================================
    // v3.0 — SIM STATUS (contador/limite visual)
    // ============================================================

    private fun actualizarSimStatusUI() {
        val tv1 = findViewById<android.widget.TextView>(R.id.tvSimStatus1) ?: return
        val tv2 = findViewById<android.widget.TextView>(R.id.tvSimStatus2) ?: return
        val dot1 = findViewById<View>(R.id.dotSimStatus1) ?: return
        val dot2 = findViewById<View>(R.id.dotSimStatus2) ?: return
        val banner = findViewById<View>(R.id.cardFilaPausada)
        val bannerDetalhe = findViewById<android.widget.TextView>(R.id.tvFilaPausadaDetalhe)

        // 3.3 · o hero do Início já mostra os envios de hoje. Este cartão só acrescenta
        // informação quando os DOIS SIM esgotaram (a partir daí a fila pára até 00:00).
        // Antes aparecia sempre e o Início dizia "0/10 0/10" duas vezes.
        val ambosEsgotadosCfg =
            settings.countSim1 >= settings.limiteSim1.coerceAtLeast(1) &&
            settings.countSim2 >= settings.limiteSim2.coerceAtLeast(1)
        findViewById<View>(R.id.cardSimStatus)?.visibility =
            if (ambosEsgotadosCfg) View.VISIBLE else View.GONE

        val c1 = settings.countSim1
        val l1 = settings.limiteSim1.coerceAtLeast(1)
        val c2 = settings.countSim2
        val l2 = settings.limiteSim2.coerceAtLeast(1)

        val cor1 = corContador(c1, l1)
        val cor2 = corContador(c2, l2)

        tv1.text = c1.toString() + "/" + l1
        tv1.setTextColor(cor1)
        dot1.setBackgroundColor(cor1)

        tv2.text = c2.toString() + "/" + l2
        tv2.setTextColor(cor2)
        dot2.setBackgroundColor(cor2)

        // Banner: só se AMBOS limite
        if (banner != null) {
            if (c1 >= l1 && c2 >= l2) {
                banner.visibility = View.VISIBLE
                bannerDetalhe?.text = "SIM1 " + c1 + "/" + l1 +
                    " · SIM2 " + c2 + "/" + l2 +
                    " · retoma às 00:00"
            } else {
                banner.visibility = View.GONE
            }
        }
    }

    private fun corContador(c: Int, l: Int): Int {
        val pct = if (l > 0) (c * 100 / l) else 0
        val res = when {
            pct >= 100 -> R.color.syrex_error
            pct >= 80  -> R.color.syrex_warning
            else       -> R.color.syrex_success
        }
        return androidx.core.content.ContextCompat.getColor(this, res)
    }

    // ============================================================
    // v2.5 — LIVE CARD (observação ao vivo do motor)
    // ============================================================

    private fun actualizarLiveCard() {
        val card = findViewById<View>(R.id.cardLive) ?: return

        if (!LiveState.estaAtivo()) {
            if (card.visibility != View.GONE) card.visibility = View.GONE
            return
        }

        if (card.visibility != View.VISIBLE) card.visibility = View.VISIBLE

        val tvRef = findViewById<TextView>(R.id.tvLiveRef) ?: return
        val tvPassos = findViewById<TextView>(R.id.tvLivePassos) ?: return
        val tvAcao = findViewById<TextView>(R.id.tvLiveAcao) ?: return
        val tvTiming = findViewById<TextView>(R.id.tvLiveTiming) ?: return
        val tvEcra = findViewById<TextView>(R.id.tvLiveEcra) ?: return

        tvRef.text = LiveState.ref.ifBlank { "—" }
        tvPassos.text = LiveState.passoAtual.toString() + "/" + LiveState.passoTotal.toString()

        tvAcao.text = if (LiveState.passoDescricao.isNotBlank()) {
            LiveState.passoDescricao
        } else {
            LiveState.acao.ifBlank { "a iniciar…" }
        }

        val totalSeg = Formatters.dec(LiveState.idadeMs() / 1000f, 1)
        val restanteMs = LiveState.timeoutRestanteMs()
        val restanteSeg = Formatters.dec(restanteMs / 1000f, 1)

        val timing = StringBuilder()
        timing.append("").append(totalSeg).append("s")
        if (restanteMs in 100L..59_900L) {
            timing.append(" · aguarda até ").append(restanteSeg).append("s")
        }
        if (LiveState.acao.isNotBlank() && LiveState.passoDescricao.isNotBlank()) {
            timing.append(" · ").append(LiveState.acao)
        }
        tvTiming.text = timing.toString()

        val pctPassos = if (LiveState.passoTotal > 0) {
            ((LiveState.passoAtual * 100) / LiveState.passoTotal).coerceIn(5, 100)
        } else 10
        findViewById<LinearProgressIndicator>(R.id.progressLivePassos)?.setProgressCompat(pctPassos, true)

        if (LiveState.ultimoEcra.isNotBlank()) {
            if (tvEcra.visibility != View.VISIBLE) tvEcra.visibility = View.VISIBLE
            tvEcra.text = LiveState.ultimoEcra.take(300)
        } else {
            if (tvEcra.visibility != View.GONE) tvEcra.visibility = View.GONE
        }

        actualizarLiveDots()

        actualizarSimStatusUI()

        // v2.6 — Toast quando timeout se aproxima (só 1x por ref)
        if (restanteMs in 500L..1500L && LiveState.ref != ultimoAvisoTimeoutRef) {
            ultimoAvisoTimeoutRef = LiveState.ref
            Toast.makeText(this, "⚠ Timeout em breve", Toast.LENGTH_SHORT).show()
        }
        // reset quando nova ref
        if (LiveState.ref != ultimoAvisoTimeoutRef && restanteMs > 5000L) {
            ultimoAvisoTimeoutRef = ""
        }

        // listeners dos botões do card (idempotente — só ativa 1x)
        val btnCancelar = findViewById<com.google.android.material.button.MaterialButton>(R.id.btnCancelarLive)
        val btnVerLog = findViewById<com.google.android.material.button.MaterialButton>(R.id.btnVerLogLive)
        if (btnCancelar != null && btnCancelar.tag == null) {
            btnCancelar.tag = "bound"
            btnCancelar.setOnClickListener {
                try {
                    com.meganet.syrex.ussd.UssdScreen.clickCancel()
                    Toast.makeText(this, "Cancelar enviado", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Erro: " + e.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (btnVerLog != null && btnVerLog.tag == null) {
            btnVerLog.tag = "bound"
            btnVerLog.setOnClickListener {
                if (LiveState.ref.isNotBlank()) {
                    val i = Intent(this, com.meganet.syrex.ui.TimelineActivity::class.java)
                    i.putExtra(com.meganet.syrex.ui.TimelineActivity.EXTRA_REF, LiveState.ref)
                    startActivity(i)
                }
            }
        }
    }

    private fun actualizarLiveDots() {
        val box = findViewById<android.widget.LinearLayout>(R.id.boxLiveDots) ?: return
        val total = LiveState.passoTotal
        val atual = LiveState.passoAtual
        if (total <= 0) {
            if (box.visibility != View.GONE) box.visibility = View.GONE
            return
        }
        if (box.visibility != View.VISIBLE) box.visibility = View.VISIBLE
        if (box.childCount != total) {
            box.removeAllViews()
            val size = (8 * resources.displayMetrics.density).toInt()
            val margin = (3 * resources.displayMetrics.density).toInt()
            for (i in 0 until total) {
                val dot = View(this)
                val lp = android.widget.LinearLayout.LayoutParams(size, size)
                lp.marginEnd = margin
                dot.layoutParams = lp
                box.addView(dot)
            }
        }
        for (i in 0 until box.childCount) {
            val corRes = when {
                i < atual - 1 -> R.color.syrex_success
                i == atual - 1 -> R.color.syrex_warning
                else -> R.color.syrex_divider
            }
            box.getChildAt(i).setBackgroundColor(
                androidx.core.content.ContextCompat.getColor(this, corRes)
            )
        }
    }

    // ESTATÍSTICAS AVANÇADAS
    // ============================================================

    private fun actualizarEstatisticasAvancadasUI() {
        val inicioHoje = inicioDoDia(0)
        val inicioOntem = inicioDoDia(1)
        val todosPedidos = pedidos.todos()
        val lista = todosPedidos.filter { it.criadoEm >= inicioHoje }
        val listaOntem = todosPedidos.filter { it.criadoEm in inicioOntem until inicioHoje }

        val nDiario  = lista.count { it.tipoPacote == TipoPacote.DIARIO }
        val nSemanal = lista.count { it.tipoPacote == TipoPacote.SEMANAL }
        val nMensal  = lista.count { it.tipoPacote == TipoPacote.MENSAL || it.tipoPacote == TipoPacote.TRANSFER_MT }
        val total    = nDiario + nSemanal + nMensal

        val corDiario  = ContextCompat.getColor(this, R.color.syrex_primary)
        val corSemanal = ContextCompat.getColor(this, R.color.syrex_info)
        val corMensal  = ContextCompat.getColor(this, R.color.syrex_warning)

        donutChart.setData(
            listOf(
                DonutChartView.Segment(nDiario.toFloat(),  corDiario),
                DonutChartView.Segment(nSemanal.toFloat(), corSemanal),
                DonutChartView.Segment(nMensal.toFloat(),  corMensal)
            )
        )

        fun pct(n: Int): String {
            if (total <= 0) return "0%"
            return String.format(Locale.getDefault(), "%.1f%%", n * 100f / total)
        }

        tvLegendaDiario.text  = "Diário    $nDiario (${pct(nDiario)})"
        tvLegendaSemanal.text = "Semanal   $nSemanal (${pct(nSemanal)})"
        tvLegendaMensal.text  = "Mensal/MT $nMensal (${pct(nMensal)})"

        tvLegendaDiario.setTextColor(corDiario)
        tvLegendaSemanal.setTextColor(corSemanal)
        tvLegendaMensal.setTextColor(corMensal)

        val c1 = contador.countSim1()
        val l1 = contador.limiteSim1()
        val c2 = contador.countSim2()
        val l2 = contador.limiteSim2()

        val p1 = if (l1 > 0) (c1 * 100 / l1).coerceIn(0, 100) else 0
        val p2 = if (l2 > 0) (c2 * 100 / l2).coerceIn(0, 100) else 0

        progressSim1.progress = p1
        progressSim2.progress = p2
        tvUsoSim1.text = "$c1/$l1 ($p1%)"
        tvUsoSim2.text = "$c2/$l2 ($p2%)"

        // ── Performance de Hoje + Comparação vs Ontem (v3.5) ──
        val okHoje = lista.count { it.status == Pedido.Status.OK }
        val falhasHoje = lista.filter {
            it.status == Pedido.Status.ERRO ||
                it.status == Pedido.Status.INDETERMINADO ||
                it.status == Pedido.Status.LIMITE
        }
        val finalizados = okHoje + falhasHoje.size
        val taxa = if (finalizados > 0) (okHoje * 100f / finalizados) else 100f
        val tvTaxa = findViewById<TextView>(R.id.tvStatsTaxaSucesso)
        tvTaxa?.text = if (finalizados == 0) "—" else Formatters.dec(taxa.toFloat(), 0) + "%"
        tvTaxa?.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    finalizados == 0 -> R.color.syrex_on_surface_variant
                    taxa >= 90f -> R.color.syrex_success
                    taxa >= 75f -> R.color.syrex_warning
                    else -> R.color.syrex_error
                }
            )
        )

        val duracoes = lista.mapNotNull { p ->
            val d = p.concluidoEm - p.criadoEm
            if (p.status == Pedido.Status.OK && p.concluidoEm > p.criadoEm && d in 500L..600_000L) d else null
        }
        val mediaMs = if (duracoes.isNotEmpty()) duracoes.average().toLong() else 0L
        val minMs = duracoes.minOrNull() ?: 0L
        val maxMs = duracoes.maxOrNull() ?: 0L
        val fmtSeg = { ms: Long -> if (ms <= 0L) "—" else Formatters.seg(ms.toDouble()) }
        findViewById<TextView>(R.id.tvStatsTempoMedio)?.text = fmtSeg(mediaMs)

        val mbEntreguesHoje = lista.filter { it.status == Pedido.Status.OK }.sumOf { it.mb }
        findViewById<TextView>(R.id.tvStatsDetalhesVelocidade)?.text =
            "Mais rápido: ${fmtSeg(minMs)} · Mais lento: ${fmtSeg(maxMs)} · Entregue: " +
                Formatters.gb(mbEntreguesHoje)

        val okOntem = listaOntem.count { it.status == Pedido.Status.OK }
        val diff = okHoje - okOntem
        val seta = when {
            diff > 0 -> "▲ +$diff vs ontem ($okOntem)"
            diff < 0 -> "▼ $diff vs ontem ($okOntem)"
            else -> "= igual a ontem ($okOntem)"
        }
        val tvComp = findViewById<TextView>(R.id.tvStatsComparacaoOntem)
        tvComp?.text = "Hoje: $okHoje envios OK · $seta"
        tvComp?.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    diff > 0 -> R.color.syrex_success
                    diff < 0 -> R.color.syrex_warning
                    else -> R.color.syrex_on_surface_variant
                }
            )
        )

        // ── Top 3 motivos de falha de hoje (traduzidos) ──
        val tvTop = findViewById<TextView>(R.id.tvTopErrosHoje)
        if (falhasHoje.isEmpty()) {
            tvTop?.text = "✓ Zero falhas hoje — operação limpa!"
            tvTop?.setTextColor(ContextCompat.getColor(this, R.color.syrex_success))
        } else {
            val agrupados = falhasHoje
                .groupingBy { p ->
                    val raw = p.motivo.ifBlank { p.status.name }
                    com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(raw).ifBlank { raw }
                }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .take(3)
            tvTop?.text = agrupados.joinToString("\n") { (motivo, qtd) -> "• ${qtd}× — $motivo" }
            tvTop?.setTextColor(ContextCompat.getColor(this, R.color.syrex_warning))
        }
    }

    // ============================================================
    // SISTEMA
    // ============================================================

    private fun actualizarSistemaUI() {
        val online   = NetworkGate.isOnline
        val acessOn  = SyrexAccessibilityService.isEnabled()
        val licOk    = licenseManager.temLicencaValida()
        val motorOn  = ExecutorService.isRunning

        val (texto, corRes) = when {
            !online  -> "Sem ligação" to R.color.syrex_error
            !acessOn -> "Acessibilidade OFF" to R.color.syrex_warning
            !licOk   -> "Licença inválida" to R.color.syrex_error
            else     -> "Tudo a funcionar" to R.color.syrex_success
        }
        val cor = ContextCompat.getColor(this, corRes)
        tvSistemaStatus.text = texto
        tvSistemaStatus.setTextColor(cor)
        dotSistema.setBackgroundColor(cor)

        // 3.2 · o anel conta os 4 canais do bot, n\u00e3o estados locais
        actualizarCanaisBot()

        tvRedeStatus.text = if (online) "Online" else "Offline"
        tvRedeStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (online) R.color.syrex_success else R.color.syrex_error
            )
        )

        val bateria = bateriaPct()
        tvBateriaStatus.text = if (bateria != null) "$bateria%" else "—"
        val corBat = when {
            bateria == null -> R.color.syrex_on_surface_variant
            bateria >= 50   -> R.color.syrex_success
            bateria >= 20   -> R.color.syrex_warning
            else            -> R.color.syrex_error
        }
        tvBateriaStatus.setTextColor(ContextCompat.getColor(this, corBat))

        tvMemoriaStatus.text = memoriaUso()

        tvSistemaInfo.text = buildString {
            append("Motor: ")
            append(if (motorOn) "ON" else "OFF")
            append(" · Acessib.: ")
            append(if (acessOn) "ON" else "OFF")
            append(" · Licença: ")
            append(if (licOk) "OK" else "SEM")
            append(" · WS: ")
            append(ExecutorService.wsEstado)
        }

        val hojeIni = inicioDoDia(0)
        val todosP = pedidos.todos()
        val errosHoje = todosP.count { it.criadoEm >= hojeIni && it.status == Pedido.Status.ERRO }
        val indetAbertos = todosP.count { it.status == Pedido.Status.INDETERMINADO }
        findViewById<TextView>(R.id.tvErrosCardSubtitulo)?.let { tv ->
            when {
                indetAbertos > 0 -> {
                    tv.text = "?$indetAbertos indeterminado(s) · $errosHoje falha(s) hoje"
                    tv.setTextColor(ContextCompat.getColor(this, R.color.syrex_warning))
                }
                errosHoje > 0 -> {
                    tv.text = "✕ $errosHoje falha(s) hoje — toca para ver detalhes"
                    tv.setTextColor(ContextCompat.getColor(this, R.color.syrex_error))
                }
                else -> {
                    tv.text = "✓ Zero falhas hoje — tudo limpo"
                    tv.setTextColor(ContextCompat.getColor(this, R.color.syrex_success))
                }
            }
        }

        // 3.2 · L7 — o caso que já não acontece: a app pára quando o erro se repete.
        val parados = todosP.filter { it.erroIgual }
        findViewById<TextView>(R.id.tvCasoJaNaoContagem)?.text = parados.size.toString()
        findViewById<TextView>(R.id.tvCasoJaNaoUltimo)?.text =
            parados.maxByOrNull { it.criadoEm }?.let { Formatters.hora(it.criadoEm) } ?: "—"
        findViewById<TextView>(R.id.tvCasoJaNaoTitulo)?.text = if (parados.isEmpty()) {
            "ainda não aconteceu aqui"
        } else {
            "o mesmo erro já não se repete"
        }
        findViewById<TextView>(R.id.tvCasoJaNaoTexto)?.text = if (parados.isEmpty()) {
            "quando a operadora devolve o mesmo erro duas vezes, a app pára e não insiste. Ainda não houve nenhum caso neste telefone."
        } else {
            "quando a operadora devolve o mesmo erro duas vezes, a app pára e não insiste. Já parou ${parados.size} pedido(s) assim."
        }
    }

    /** 3.2 · Idade de uma leitura em texto curto. -1 = sem leitura. */
    private fun idadeTexto(ms: Long): String {
        if (ms < 0L) return "sem dados"
        val s = ms / 1000L
        return when {
            s <= 1L -> "agora"
            s < 60L -> "${s}s"
            s < 3600L -> "${s / 60L}m"
            else -> "${s / 3600L}h"
        }
    }

    /**
     * 3.2 · Canais do bot no ecrã Sistema.
     * Verde só com sucesso dentro da janela (executor 30s, ws 10s, heartbeat 90s).
     * Sem leitura → cinzento "sem dados". A idade é o tempo desde a última mudança
     * que a app viu; o serviço não expõe o instante do último poll/resposta.
     */
    private fun actualizarCanaisBot() {
        val agora = System.currentTimeMillis()

        val ws = ExecutorService.wsEstado
        if (ws != canalWsAnterior) {
            canalWsAnterior = ws
            canalWsDesde = agora
        }
        val motor = ExecutorService.estadoAtual
        if (motor != canalMotorAnterior) {
            canalMotorAnterior = motor
            canalMotorDesde = agora
        }
        val hbOk = com.meganet.syrex.util.Heartbeat.totalEnviosOk()
        if (hbOk != canalHbAnterior) {
            canalHbAnterior = hbOk
            canalHbDesde = agora
        }

        val motorActivo = ExecutorService.isRunning
        val hbIdade = com.meganet.syrex.util.Heartbeat.ultimoEnvioAgoraMs()
        val hbFalhas = com.meganet.syrex.util.Heartbeat.totalEnviosFalha()
        val wsAberto = ws.contains("ABERTO", true) || ws.contains("OPEN", true)
        val lic = licenseManager.estadoAtual()
        val licOk = licenseManager.temLicencaValida()

        // nome, sub-linha, idade, nivel (2=verde, 1=âmbar, 0=sem dados)
        data class Canal(val nome: String, val sub: String, val idade: String, val nivel: Int)

        val canais = listOf(
            // 3.3 · motor parado é o estado NORMAL de um executor à espera.
            // Verde = motor ligado e heartbeat recente (o ciclo está a correr).
            // Âmbar = motor parado mas o bot deu sinal de vida.
            // Cinza = sem leitura nenhuma. Vermelho = motor ligado e heartbeat parado.
            Canal(
                "executor",
                "/api/executor/next · " + if (motorActivo) motor.lowercase() else "motor parado",
                idadeTexto(if (motorActivo && hbIdade > 0L) hbIdade else -1L),
                when {
                    motorActivo && hbIdade in 1..90_000L -> 2
                    motorActivo && hbIdade > 90_000L -> 0
                    motorActivo -> 1
                    hbIdade > 0L -> 1
                    else -> 0
                }
            ),
            Canal(
                "ws",
                "/syrex · " + if (wsAberto) "aberto" else "fechado",
                idadeTexto(if (canalWsDesde > 0L) agora - canalWsDesde else -1L),
                when {
                    canalWsDesde <= 0L -> 0
                    wsAberto && agora - canalWsDesde <= 10_000L -> 2
                    else -> 1
                }
            ),
            Canal(
                "heartbeat",
                "#$hbOk enviado" + if (hbFalhas > 0L) " · $hbFalhas falha(s)" else "",
                idadeTexto(hbIdade),
                when {
                    hbIdade <= 0L -> 0
                    hbIdade <= 90_000L -> 2
                    else -> 1
                }
            ),
            Canal(
                "licença",
                if (lic.licencaAte.isNotBlank()) "válida até ${lic.licencaAte}"
                else if (licOk) "válida" else "sem licença",
                if (licOk) "válida" else "sem dados",
                if (licOk) 2 else 0
            )
        )

        val box = findViewById<android.widget.LinearLayout>(R.id.boxCanaisBot)
        if (box != null) {
            if (box.childCount != canais.size) {
                box.removeAllViews()
                val inflater = android.view.LayoutInflater.from(this)
                repeat(canais.size) {
                    inflater.inflate(R.layout.view_sistema_canal, box, true)
                }
            }
            canais.forEachIndexed { i, c ->
                val linha = box.getChildAt(i) ?: return@forEachIndexed
                val cor = ContextCompat.getColor(
                    this,
                    when (c.nivel) {
                        2 -> R.color.syrex3_mint
                        1 -> R.color.syrex3_amber
                        else -> R.color.syrex3_s4
                    }
                )
                linha.findViewById<View>(R.id.dotCanal)?.setBackgroundColor(cor)
                linha.findViewById<TextView>(R.id.tvCanalNome)?.text = c.nome
                linha.findViewById<TextView>(R.id.tvCanalSub)?.text = c.sub
                linha.findViewById<TextView>(R.id.tvCanalIdade)?.apply {
                    text = c.idade
                    setTextColor(cor)
                }
            }
        }

        // 3.3 · "sem dados" NÃO é falha. Só entram na conta os canais com leitura:
        // dizer "1 de 4 canais OK" quando 3 canais nunca deram sinal é enganar.
        val comLeitura = canais.filter { it.nivel > 0 }
        val verdes = comLeitura.count { it.nivel == 2 }
        val total = comLeitura.size
        val tudoVerde = total > 0 && verdes == total
        val corAnel = ContextCompat.getColor(
            this,
            when {
                total == 0 -> R.color.syrex3_tx3
                tudoVerde -> R.color.syrex3_mint
                verdes >= 1 -> R.color.syrex3_amber
                else -> R.color.syrex3_red
            }
        )
        findViewById<com.meganet.syrex.ui.views.RingProgressView>(R.id.sistemaRing)?.let { anel ->
            anel.setProgresso(if (total == 0) 0f else verdes / total.toFloat(), animar = true)
            anel.setCorArco(corAnel)
            anel.setTextoCentral(if (total == 0) "—" else "$verdes/$total")
        }
        findViewById<TextView>(R.id.tvSistemaSaude)?.apply {
            // 3.3 · palavra de estado em vez de uma contagem para interpretar
            text = when {
                total == 0  -> "Sem dados"
                tudoVerde   -> "Ligado ao bot"
                verdes >= 1 -> "Atenção: ${total - verdes} canal(is) em falta"
                else        -> "Degradado"
            }
            setTextColor(corAnel)
        }
    }

    /** 3.2 · Suporte: sessão de partilha + estado do dispositivo (tudo real). */
    private fun actualizarSuporteUI() {
        val aPartilhar = com.meganet.syrex.remote.RemoteSupportHolder.active
        if (aPartilhar && inicioPartilha == 0L) inicioPartilha = System.currentTimeMillis()
        if (!aPartilhar) inicioPartilha = 0L

        val decorrido = if (aPartilhar) System.currentTimeMillis() - inicioPartilha else 0L
        val mm = (decorrido / 60000L).toInt()
        val ss = ((decorrido / 1000L) % 60L).toInt()
        findViewById<TextView>(R.id.tvSupSessaoTempo)?.text =
            if (aPartilhar) String.format(Locale.getDefault(), "%02d:%02d", mm, ss) else "—:—"
        findViewById<TextView>(R.id.tvSupSessaoRotulo)?.text =
            if (aPartilhar) "a partilhar há · o serviço não define limite" else "partilha parada"
        findViewById<com.meganet.syrex.ui.views.RingProgressView>(R.id.supSessaoRing)?.let { anel ->
            anel.setProgresso(if (aPartilhar) 1f else 0f, animar = true)
            anel.setCorArco(
                ContextCompat.getColor(
                    this,
                    if (aPartilhar) R.color.syrex3_mint else R.color.syrex3_s3
                )
            )
            anel.setTextoCentral(if (aPartilhar) "on" else "off")
        }

        fun pinta(dotId: Int, txtId: Int, ok: Boolean, textoOk: String, textoNao: String) {
            val cor = ContextCompat.getColor(
                this,
                if (ok) R.color.syrex3_mint else R.color.syrex3_amber
            )
            findViewById<View>(dotId)?.setBackgroundColor(cor)
            findViewById<TextView>(txtId)?.apply {
                text = if (ok) textoOk else textoNao
                setTextColor(cor)
            }
        }

        pinta(
            R.id.dotSupAcess, R.id.tvSupAcess,
            SyrexAccessibilityService.isEnabled(), "activo", "parado"
        )
        val semRestricao = try {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Exception) {
            false
        }
        pinta(
            R.id.dotSupBateria, R.id.tvSupBateria,
            semRestricao, "activa", "não"
        )
    }

    private fun bateriaPct(): Int? {
        return try {
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (pct in 0..100) pct else null
        } catch (_: Exception) {
            null
        }
    }

    private fun memoriaUso(): String {
        return try {
            val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val availGb = mi.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            val totalGb = mi.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.getDefault(), "%.1f/%.1f GB", availGb, totalGb)
        } catch (_: Exception) {
            "—"
        }
    }

    // ============================================================
    // CONSULTA / SALDO MANUAL
    // ============================================================

    private fun consultarAmbosSims() {
        if (!UssdHelper.hasCallPermission(this)) {
            pedirPermissaoTelefone()
            return
        }
        if (ExecutorService.estadoAtual.startsWith("OCUPADO") ||
            ExecutorService.estadoAtual.startsWith("REPARTIÇÃO")
        ) {
            appendLog("‖Transferência em curso — aguarda antes de consultar saldo")
            return
        }
        btnRefreshBalance.isEnabled = false
        val consultarSim2 = contador.limite("2") > 0
        appendLog(if (consultarSim2) "A actualizar saldos SIM1 e SIM2…" else "A actualizar saldo SIM1…")

        val finalizar = {
            runOnUiThread {
                actualizarSaldoUI()
                btnRefreshBalance.isEnabled = true
                try {
                    com.meganet.syrex.util.Heartbeat.enviarAgora(
                        this@MainActivity, settings, contador, pedidos, filaLocal, "saldo"
                    )
                } catch (e: Exception) {
                    appendLog("heartbeat (refresh saldo): ${e.message}")
                }
            }
        }
        transferEngine.runConsultaSaldo(
            sim = "1",
            onLog = { l -> runOnUiThread { appendLog(l) } },
            onDone = { _, _ ->
                runOnUiThread { actualizarSaldoUI() }
                if (consultarSim2) {
                    lifecycleScope.launch {
                        delay(700L)
                        transferEngine.runConsultaSaldo(
                            sim = "2",
                            onLog = { l -> runOnUiThread { appendLog(l) } },
                            onDone = { _, _ -> finalizar() }
                        )
                    }
                } else {
                    finalizar()
                }
            }
        )
    }

    private fun consultarSim(sim: String) {
        if (!UssdHelper.hasCallPermission(this)) {
            pedirPermissaoTelefone()
            return
        }
        appendLog("Consultar SIM$sim…")
        tts.iniciarUssd()
        lifecycleScope.launch {
            transferEngine.runConsultaSaldo(
                sim = sim,
                onLog = { l -> runOnUiThread { appendLog(l) } },
                onDone = { _, msg ->
                    runOnUiThread {
                        tts.terminarUssd()
                        appendLog("=== FIM ($msg) ===")
                        actualizarSaldoUI()
                        try {
                            com.meganet.syrex.util.Heartbeat.enviarAgora(
                                this@MainActivity, settings, contador, pedidos, filaLocal, "saldo"
                            )
                        } catch (e: Exception) {
                            appendLog("heartbeat (consultar sim): ${e.message}")
                        }
                    }
                }
            )
        }
    }

    private fun adicionarSaldoManual() {
        val sim = if (spinnerSim.selectedItemPosition == 1) "2" else "1"
        val tipo = if (spinnerTipo.selectedItemPosition == 1) "MT" else "MB"
        val raw = etAdicionarMb.text?.toString()?.trim().orEmpty()

        if (raw.isEmpty()) {
            Toast.makeText(this, "Insere um valor", Toast.LENGTH_SHORT).show()
            return
        }

        if (tipo == "MT") {
            val valorMt = raw.replace(",", ".").toFloatOrNull()
            if (valorMt == null || valorMt < 0f) {
                Toast.makeText(this, "Valor MT inválido", Toast.LENGTH_SHORT).show()
                return
            }
            transferEngine.balanceStore().setManualMt(sim, valorMt)
            etAdicionarMb.setText("")
            appendLog(String.format(Locale.getDefault(), "SIM%s MT = %.2f (manual)", sim, valorMt))
        } else {
            val valorMb = raw.toIntOrNull()
            if (valorMb == null || valorMb < 0) {
                Toast.makeText(this, "Valor MB inválido", Toast.LENGTH_SHORT).show()
                return
            }
            transferEngine.balanceStore().setManual(sim, valorMb)
            etAdicionarMb.setText("")
            appendLog("SIM$sim MB = $valorMb (manual)")
        }

        actualizarSaldoUI()
        try {
            com.meganet.syrex.util.Heartbeat.enviarAgora(
                this@MainActivity, settings, contador, pedidos, filaLocal, "saldo"
            )
        } catch (e: Exception) {
            appendLog("heartbeat (saldo manual): ${e.message}")
        }
    }

    private fun pedirResetContadores() {
        AlertDialog.Builder(this)
            .setTitle("Reset Contadores")
            .setMessage("Isto deve ser feito só quando trocas de cartão. Continuar?")
            .setPositiveButton("Reset") { _, _ ->
                contador.resetManual()
                // v2.2 — Reset manual deve também limpar a pausa operacional
                // (caso contrário o app fica bloqueado mesmo após reset)
                settings.limparPausaOperacional()
                settings.servicoPausado = false
                appendLog("Contadores resetados + pausa limpa")
                actualizarTudo()
                try {
                    com.meganet.syrex.util.Heartbeat.enviarAgora(
                        this@MainActivity, settings, contador, pedidos, filaLocal, "saldo"
                    )
                } catch (e: Exception) {
                    appendLog("heartbeat (reset contadores): ${e.message}")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun pedirPermissaoTelefone() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE),
            reqCall
        )
    }

    // ============================================================
    // TRANSFERÊNCIA MANUAL
    // ============================================================

    private fun testTransfer() {
        if (busy) { Toast.makeText(this, "Já em execução", Toast.LENGTH_SHORT).show(); return }
        if (!UssdHelper.hasCallPermission(this)) { pedirPermissaoTelefone(); return }
        if (!SyrexAccessibilityService.isEnabled()) {
            appendLog("Activa a acessibilidade Syrex primeiro.")
            tts.falar(VoiceEvent.ACESSIBILIDADE_OFF)
            return
        }

        val balanceStore = transferEngine.balanceStore()
        val escolha = contador.escolherSimComSaldo("1", 100, balanceStore)

        when (escolha.motivo) {
            MotivoSim.LIMITE_CONTADORES -> {
                appendLog("⚠ Limite atingido — ambos SIM esgotados")
                tts.falar(VoiceEvent.LIMITE)
                return
            }
            MotivoSim.SALDO_INSUFICIENTE -> {
                val s1 = balanceStore.get("1").mb
                val s2 = balanceStore.get("2").mb
                appendLog("⚠ Saldo insuficiente — SIM1=$s1 SIM2=$s2")
                tts.falar(
                    VoiceEvent.SALDO_INSUFICIENTE,
                    mapOf(
                        "X" to (s1?.toString() ?: "?"),
                        "Y" to (s2?.toString() ?: "?")
                    )
                )
                return
            }
            MotivoSim.SEM_DISPONIVEL -> {
                appendLog("⚠ Nenhum SIM disponível (contador ou saldo)")
                return
            }
            MotivoSim.OK, MotivoSim.PREFERIDO_ESGOTADO -> {}
        }

        val simEscolhido = escolha.sim

        val req = TransferRequest(
            ref = "JOB_TEST_${System.currentTimeMillis()}",
            numero = "258849678637",
            mb = 100,
            preferredSim = simEscolhido,
            tentativa = 1
        )
        pedidos.adicionar(Pedido(
            ref = req.ref, numero = req.numero, mb = req.mb, sim = simEscolhido
        ))
        actualizarPedidosUI()
        startTransfer(req, sendCallback = true)
    }

    /**
     * 3.3 · A prova do envio tem de sobreviver ao diálogo: grava no pedido o
     * texto da operadora e o saldo antes/depois que o TransferResult trouxe.
     * Se o motor não devolveu saldo, fica null e o detalhe mostra "—".
     */
    private fun guardarProvaDoEnvio(ref: String, r: TransferResult) {
        try {
            val actual = pedidos.porRef(ref) ?: return
            pedidos.substituir(
                actual.copy(
                    respostaOperadora = r.respostaOperadora.take(500),
                    saldoAntesMb = r.saldoAntes ?: actual.saldoAntesMb,
                    saldoDepoisMb = r.saldoDepois ?: actual.saldoDepoisMb
                )
            )
        } catch (e: Exception) {
            appendLog("prova do envio não gravada: ${e.message}")
        }
    }

    private fun startTransfer(req: TransferRequest, sendCallback: Boolean) {
        if (ExecutorService.isRunning) {
            Toast.makeText(
                this,
                "Desliga o motor antes de executar transferência manual (evita colisão USSD)",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (busy) return
        busy = true

        appendLog("TRANSFER ${req.ref} — ${req.mb}MB → ${req.numero} (SIM${req.preferredSim})")
        pedidos.actualizarStatus(req.ref, Pedido.Status.INICIANDO)
        tts.iniciarUssd()
        pedidos.actualizarStatus(req.ref, Pedido.Status.PROCESSANDO)

        transferEngine.runTransfer(
            req.copy(testeManual = true),
            onLog = { line -> runOnUiThread { appendLog(line) } },
            onDone = { r ->
                runOnUiThread {
                    tts.terminarUssd()
                    // 3.3 · a prova fica gravada no pedido antes de o detalhe ser aberto
                    provaDoEnvio[req.ref] = Triple(r.saldoAntes, r.saldoDepois, r.respostaOperadora.take(500))
                    guardarProvaDoEnvio(req.ref, r)
                    appendLog("=== ${r.status} | ${r.estado} | ${r.erroMotivo} ===")
                    busy = false
                    actualizarSaldoUI()

                    if (r.status == "OK") {
                        stats.registarSucesso(req.mb)
                        if (contador.podeTransferir(r.sim)) {
                            contador.incrementar(r.sim)
                        }
                        pedidos.actualizarStatus(req.ref, Pedido.Status.OK)
                        tts.falar(VoiceEvent.SUCESSO)

                        if (stats.verificarMarco50(contador)) {
                            appendLog("Marco 50% atingido")
                        }
                        if (contador.ambosEsgotados()) {
                            tts.falar(VoiceEvent.LIMITE)
                            appendLog("⚠ Limite atingido — troca os cartões")
                        }
                    } else {
                        stats.registarFalha()
                        pedidos.actualizarStatus(req.ref, Pedido.Status.ERRO, r.erroMotivo)
                        tts.falar(VoiceEvent.FALHA, mapOf("MOTIVO" to (r.erroMotivo.ifBlank { "desconhecido" })))
                    }

                    actualizarStatsUI()
                    actualizarPedidosUI()
                    actualizarMotorUI()
                    actualizarUltimaOperacaoUI()
                    actualizarSistemaUI()

                    if (sendCallback) sendTransferCallback(req, r.status, r.estado, r.sim, r.erroMotivo)
                }
            }
        )
    }

    private fun sendTransferCallback(
        req: TransferRequest, status: String, estado: String, sim: String, erroMotivo: String
    ) {
        val url = settings.botUrl
        if (url.isEmpty()) return
        val body = buildCallbackBody(
            ref = req.ref, status = status, estado = estado, sim = sim,
            numero = req.numero, mb = req.mb, tentativa = req.tentativa, erroMotivo = erroMotivo
        )
        lifecycleScope.launch {
            try {
                val resp = withContext(Dispatchers.IO) { ApiClient.get(url).transferiste(body) }
                runOnUiThread { appendLog("callback HTTP ${resp.code()}") }
            } catch (e: Exception) {
                runOnUiThread { appendLog("callback ERRO ${e.message}") }
            }
        }
    }

    // ============================================================
    // CALLBACK / POLL
    // ============================================================

    private fun buildCallbackBody(
        ref: String, status: String = "OK", estado: String = "SUCESSO",
        sim: String = "1", numero: String = "258800000000", mb: Int = 0,
        tentativa: Int = 1, erroMotivo: String = ""
    ): JsonObject = JsonObject().apply {
        addProperty("token", settings.tokenEfetivo())
        addProperty("ref", ref)
        addProperty("status", status)
        addProperty("estado", estado)
        addProperty("sim", sim)
        addProperty("numero", numero)
        addProperty("mb", mb)
        addProperty("tentativa", tentativa)
        addProperty("erro_motivo", erroMotivo)
        addProperty("device_id", settings.deviceId)
        addProperty("count_sim1", contador.countSim1())
        addProperty("count_sim2", contador.countSim2())
        addProperty("timestamp", System.currentTimeMillis() / 1000)
    }

    private fun testCallback() {
        val url = settings.botUrl
        if (url.isEmpty()) { Toast.makeText(this, "Configura URL nas Definições", Toast.LENGTH_SHORT).show(); return }
        val ref = "TEST_APP_${System.currentTimeMillis()}"
        appendLog("A enviar callback $ref…")
        lifecycleScope.launch {
            try {
                val resp = withContext(Dispatchers.IO) {
                    ApiClient.get(url).transferiste(buildCallbackBody(ref = ref))
                }
                appendLog("CALLBACK HTTP ${resp.code()}\n${resp.body() ?: resp.errorBody()?.string()}")
            } catch (e: Exception) {
                appendLog("CALLBACK ERRO ${e.message}")
            } finally {
            }
        }
    }

    private fun testPoll() {
        val url = settings.botUrl
        if (url.isEmpty()) { Toast.makeText(this, "Configura URL nas Definições", Toast.LENGTH_SHORT).show(); return }
        val body = JsonObject().apply {
            addProperty("token", settings.tokenEfetivo())
            addProperty("device_id", settings.deviceId)
        }
        appendLog("A fazer poll…")
        lifecycleScope.launch {
            try {
                val resp = withContext(Dispatchers.IO) { ApiClient.get(url).next(body) }
                appendLog("POLL HTTP ${resp.code()}\n${resp.body() ?: resp.errorBody()?.string()}")
            } catch (e: Exception) {
                appendLog("POLL ERRO ${e.message}")
            } finally {
            }
        }
    }

    private fun testConsultaSaldo() {
        if (!UssdHelper.hasCallPermission(this)) { pedirPermissaoTelefone(); return }
        val acc = if (SyrexAccessibilityService.isEnabled()) "ON" else "OFF"
        appendLog("A consultar saldo *100#… (Acc: $acc)")
        tts.iniciarUssd()

        UssdHelper.sendUssdSilent(this, "*100#") { ok, resp ->
            runOnUiThread {
                if (ok) {
                    appendLog("✓ Resposta: $resp")
                    val mb = Regex("""(\d+)\s*MB""", RegexOption.IGNORE_CASE)
                        .find(resp)?.groupValues?.get(1)?.toIntOrNull()
                    if (mb != null) {
                        transferEngine.balanceStore()
                            .setFromUssdCompleto("1", mb, null, forcar = true)
                        actualizarSaldoUI()
                        try {
                            com.meganet.syrex.util.Heartbeat.enviarAgora(
                                this@MainActivity, settings, contador, pedidos, filaLocal, "saldo"
                            )
                        } catch (e: Exception) { appendLog("heartbeat (saldo): ${e.message}") }
                    }
                    tts.terminarUssd()
                } else {
                    appendLog("Silencioso falhou → visível")
                    transferEngine.runConsultaSaldo(
                        sim = "1",
                        onLog = { line -> runOnUiThread { appendLog(line) } },
                                                    onDone = { _, msg ->
                            runOnUiThread {
                                tts.terminarUssd()
                                appendLog("=== FIM ($msg) ===")
                                actualizarSaldoUI()
                                try {
                                    com.meganet.syrex.util.Heartbeat.enviarAgora(
                                        this@MainActivity, settings, contador, pedidos, filaLocal, "saldo"
                                    )
                                } catch (e: Exception) { appendLog("heartbeat (saldo): ${e.message}") }
                            }
                        }
                    )
                }
            }
        }
    }

    // ============================================================
    // DIAGNÓSTICO
    // ============================================================

    private fun testDiagnostico() {
        if (diagnosticoEmCurso) {
            Toast.makeText(this, "Diagnóstico já em curso", Toast.LENGTH_SHORT).show()
            return
        }
        if (!UssdHelper.hasCallPermission(this)) { pedirPermissaoTelefone(); return }

        diagnosticoEmCurso = true
        btnDiagnosticoSistema.isEnabled = false

        lifecycleScope.launch {
            try {
                val sb = StringBuilder()
                sb.append("=== DIAGNÓSTICO ===\n")
                sb.append("Acessibilidade: ${if (SyrexAccessibilityService.isEnabled()) "ON" else "OFF"}\n\n")
                setStatus(sb.toString())
                repeat(10) { i -> appendDiag(sb, i, "pré"); delay(500) }
                sb.append("\n>>> *100# VISÍVEL\n")
                setStatus(sb.toString())
                UssdHelper.sendUssdVisible(this@MainActivity, "*100#", simSlot = 0)
                delay(800)
                repeat(20) { i -> appendDiag(sb, i, "ussd"); delay(500) }
                sb.append("\n=== FIM ===\n")
                setStatus(sb.toString())
            } finally {
                btnDiagnosticoSistema.isEnabled = true
                diagnosticoEmCurso = false
            }
        }
    }

    private fun appendDiag(sb: StringBuilder, i: Int, fase: String) {
        val txt = SyrexAccessibilityService.lastScreenText
        val pkg = SyrexAccessibilityService.lastScreenPackage
        sb.append("--- $fase t=${i * 500}ms | pkg=$pkg\n")
        sb.append(if (txt.isNotBlank()) "texto: ${txt.take(150).replace("\n", " | ")}\n" else "texto: (vazio)\n")
        sb.append("\n")
        setStatus(sb.toString())
    }

    // ============================================================
    // LOGS (coloridos)
    // ============================================================

    private fun appendLog(msg: String) {
        // 3.3 · nenhuma linha do registo sem hora: um log sem hora não prova nada.
        // As linhas que já trazem HH:mm:ss não são carimbadas duas vezes.
        val _hora = Formatters.horaComSegundos()
        val _pronta = if (kRegexHora.containsMatchIn(msg)) msg else "$_hora  $msg"
        val atual = tvStatus.text?.toString().orEmpty()
        val nova = "$atual\n$_pronta".trim()
        val linhas = nova.split("\n")
        val texto = if (linhas.size > 40) linhas.takeLast(40).joinToString("\n") else nova
        tvStatus.text = renderLogColorido(texto)
        deslocarRegistoParaFim()
    }

    private fun setStatus(msg: String) {
        tvStatus.text = msg
        deslocarRegistoParaFim()
    }

    /** 3.2 · L7 — a janela de 190 dp mostra sempre a linha mais recente. */
    private fun deslocarRegistoParaFim() {
        val caixa = findViewById<ScrollView>(R.id.scrollRegisto) ?: return
        caixa.post {
            caixa.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun renderLogColorido(texto: String): CharSequence {
        if (texto.isBlank()) return texto

        val span = SpannableString(texto)

        val corErr   = ContextCompat.getColor(this, R.color.syrex_error)
        val corOk    = ContextCompat.getColor(this, R.color.syrex_success)
        val corWarn  = ContextCompat.getColor(this, R.color.syrex_warning)
        val corMuted = ContextCompat.getColor(this, R.color.syrex_on_surface_variant)

        Regex("""\d{2}:\d{2}:\d{2}""").findAll(texto).forEach { m ->
            span.setSpan(
                ForegroundColorSpan(corMuted),
                m.range.first,
                m.range.last + 1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        val corInfo = ContextCompat.getColor(this, R.color.syrex_accent)
        aplicarCor(span, texto, listOf("ERRO", "✕", "✗", "✕", "FALHA", "falhou", "HTTP 4", "HTTP 5"), corErr)
        aplicarCor(span, texto, listOf("✓", "OK", "HTTP 200", "Sucesso", "SUCESSO", "LIGADO", "WS✓"), corOk)
        aplicarCor(span, texto, listOf("⚠", "aguarda", "Aguarda", "pausa", "INDETERMINADO", "FAILOVER", "SALDO"), corWarn)
        aplicarCor(span, texto, listOf("SIM1", "SIM2", "SIM 1", "SIM 2", "BOT"), corInfo)
        Regex("\\b\\d+(\\.\\d+)?s\\b").findAll(texto).forEach { m ->
            span.setSpan(
                ForegroundColorSpan(corInfo),
                m.range.first,
                m.range.last + 1,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        return span
    }

    private fun aplicarCor(span: SpannableString, texto: String, palavras: List<String>, cor: Int) {
        for (kw in palavras) {
            var idx = texto.indexOf(kw, ignoreCase = false)
            while (idx >= 0) {
                span.setSpan(
                    ForegroundColorSpan(cor),
                    idx,
                    idx + kw.length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                idx = texto.indexOf(kw, idx + kw.length)
            }
        }
    }

    private fun partilharLogs() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Syrex — logs")
            putExtra(Intent.EXTRA_TEXT, tvStatus.text?.toString() ?: "(sem logs)")
        }
        startActivity(Intent.createChooser(intent, "Partilhar logs"))
    }

    // ============================================================
    // v2.2 — ABA SALDOS
    // ============================================================
    private fun actualizarSaldosTabUI() {
        val store = transferEngine.balanceStore()
        val b1 = store.get("1")
        val b2 = store.get("2")
        val c1 = contador.countSim1()
        val l1 = contador.limiteSim1()
        val c2 = contador.countSim2()
        val l2 = contador.limiteSim2()
        val p1 = if (l1 > 0) (c1 * 100 / l1).coerceIn(0, 100) else 0
        val p2 = if (l2 > 0) (c2 * 100 / l2).coerceIn(0, 100) else 0

        val fmtComGb = { mb: Int? ->
            if (mb == null) "— MB"
            else if (mb >= 1024) "${Formatters.mb(mb)} (${Formatters.gb(mb)})"
            else Formatters.mb(mb)
        }
        findViewById<TextView>(R.id.tvSaldosSim1Mb)?.apply {
            text = fmtComGb(b1.mb)
            setTextColor(corSaldoMb(b1.mb))
        }
        findViewById<TextView>(R.id.tvSaldosSim2Mb)?.apply {
            text = fmtComGb(b2.mb)
            setTextColor(corSaldoMb(b2.mb))
        }
        findViewById<TextView>(R.id.tvSaldosSim1Mt)?.text = formatarMt(b1.mt)
        findViewById<TextView>(R.id.tvSaldosSim2Mt)?.text = formatarMt(b2.mt)
        val rest1 = (l1 - c1).coerceAtLeast(0)
        val rest2 = (l2 - c2).coerceAtLeast(0)
        findViewById<TextView>(R.id.tvSaldosSim1Meta)?.text =
            "Contador $c1/$l1 (restam $rest1) · ${Formatters.idade(b1.updatedAt)}"
        findViewById<TextView>(R.id.tvSaldosSim2Meta)?.text =
            "Contador $c2/$l2 (restam $rest2) · ${Formatters.idade(b2.updatedAt)}"

        val corProg = { pct: Int ->
            ContextCompat.getColor(
                this,
                when {
                    pct >= 100 -> R.color.syrex_error
                    pct >= 70 -> R.color.syrex_warning
                    else -> R.color.syrex_success
                }
            )
        }
        findViewById<ProgressBar>(R.id.progressSaldosSim1)?.apply {
            progress = p1
            progressTintList = ColorStateList.valueOf(corProg(p1))
        }
        findViewById<ProgressBar>(R.id.progressSaldosSim2)?.apply {
            progress = p2
            progressTintList = ColorStateList.valueOf(corProg(p2))
        }
        findViewById<View>(R.id.dotSaldosSim1)?.setBackgroundColor(corIdade(b1.updatedAt))
        findViewById<View>(R.id.dotSaldosSim2)?.setBackgroundColor(corIdade(b2.updatedAt))

        // v3.0 — repartição do stock (só valores reais; sem dados, fica SIM 1)
        val mb1 = b1.mb ?: 0
        val mb2 = b2.mb ?: 0
        val somaMb = mb1 + mb2
        val fracao1 = if (somaMb <= 0) 1f else mb1.toFloat() / somaMb
        findViewById<LinearLayout>(R.id.splitSaldos)?.let { barra ->
            if (barra.childCount == 2) {
                (barra.getChildAt(0).layoutParams as LinearLayout.LayoutParams).weight =
                    fracao1.coerceIn(0.0001f, 0.9999f)
                (barra.getChildAt(1).layoutParams as LinearLayout.LayoutParams).weight =
                    (1f - fracao1).coerceIn(0.0001f, 0.9999f)
                barra.requestLayout()
            }
        }
        findViewById<TextView>(R.id.tvSplitSaldosLegenda)?.text =
            "SIM 1 ${Formatters.mb(b1.mb)} MB · SIM 2 ${Formatters.mb(b2.mb)} MB"

        val totalStockMb = (b1.mb ?: 0) + (b2.mb ?: 0)
        val totalRest = rest1 + rest2
        findViewById<TextView>(R.id.tvSaldosTotalResumo)?.text =
            "Stock total: ${Formatters.mb(totalStockMb)} (${Formatters.gb(totalStockMb)}) · Restam $totalRest envios hoje"

        val alertas = mutableListOf<String>()
        if ((b1.mb ?: 0) < 500) alertas.add("⚠ SIM1 com pouco MB (${Formatters.mb(b1.mb)})")
        if ((b2.mb ?: 0) < 500) alertas.add("⚠ SIM2 com pouco MB (${Formatters.mb(b2.mb)})")
        if (c1 >= l1) alertas.add("⚠ SIM1 no limite diário ($c1/$l1)")
        if (c2 >= l2) alertas.add("⚠ SIM2 no limite diário ($c2/$l2)")
        val tvA = findViewById<TextView>(R.id.tvSaldosAlerta)
        if (alertas.isEmpty()) {
            tvA?.text = "✓ Sem alertas de saldo — stock saudável."
            tvA?.setTextColor(ContextCompat.getColor(this, R.color.syrex_success))
        } else {
            tvA?.text = alertas.joinToString("\n")
            tvA?.setTextColor(ContextCompat.getColor(this, R.color.syrex_warning))
        }
    }

    // ============================================================
    // v3.5 — SINTONIA COM O BOT + ALERTAS DA HOME
    // ============================================================
    private fun actualizarBotSyncUI() {
        val ws = ExecutorService.wsEstado
        val hb = com.meganet.syrex.util.Heartbeat.resumoEstado()
        val cbPend = com.meganet.syrex.util.CallbackQueue.tamanho()
        val filaN = filaLocal.tamanho()
        val online = NetworkGate.isOnline

        val corDot = when {
            !online -> R.color.syrex_error
            cbPend > 0 || ws.contains("OFF", ignoreCase = true) || ws.contains("reconect", ignoreCase = true) -> R.color.syrex_warning
            else -> R.color.syrex_success
        }
        findViewById<View>(R.id.dotBotSync)?.setBackgroundColor(ContextCompat.getColor(this, corDot))
        findViewById<TextView>(R.id.tvBotSyncStatus)?.text = buildString {
            append("WS: $ws · HB: $hb")
            if (cbPend > 0 || filaN > 0) {
                append("\nFila local: $filaN · Callbacks pendentes: $cbPend")
            }
        }
    }

    private fun actualizarAlertasHomeUI() {
        val card = findViewById<MaterialCardView>(R.id.cardAtencaoHome) ?: return
        val tvTit = findViewById<TextView>(R.id.tvAtencaoTitulo)
        val tvDet = findViewById<TextView>(R.id.tvAtencaoDetalhe)
        val tvAcao = findViewById<TextView>(R.id.tvAtencaoAcao)

        val acessOn = SyrexAccessibilityService.isEnabled()
        val indet = pedidos.todos().count { it.status == Pedido.Status.INDETERMINADO }
        val cbPend = com.meganet.syrex.util.CallbackQueue.tamanho()
        val store = transferEngine.balanceStore()
        val mb1 = store.get("1").mb
        val mb2 = store.get("2").mb
        val baixoSim1 = mb1 != null && mb1 < 500
        val baixoSim2 = mb2 != null && mb2 < 500

        // 3.2 · faixa "por confirmar" logo abaixo do cartão SIM
        findViewById<View>(R.id.cardPorConfirmar)?.let { faixa ->
            faixa.visibility = if (indet > 0) View.VISIBLE else View.GONE
            if (indet > 0) {
                findViewById<TextView>(R.id.tvPorConfirmarSub)?.text =
                    "$indet pedido(s) por confirmar — confirma no SMS antes de reenviar"
            }
        }

        when {
            !acessOn -> {
                card.visibility = View.VISIBLE
                card.strokeColor = ContextCompat.getColor(this, R.color.syrex_error)
                tvTit?.text = "✕ ACESSIBILIDADE DESLIGADA"
                tvTit?.setTextColor(ContextCompat.getColor(this, R.color.syrex_error))
                tvDet?.text = "O Syrex precisa do serviço de Acessibilidade activo para executar USSD."
                tvAcao?.text = "Activar →"
            }
            indet > 0 -> {
                card.visibility = View.VISIBLE
                card.strokeColor = ContextCompat.getColor(this, R.color.syrex_warning)
                tvTit?.text = "?$indet PEDIDO(S) INDETERMINADO(S)"
                tvTit?.setTextColor(ContextCompat.getColor(this, R.color.syrex_warning))
                tvDet?.text = "Confirma no SMS se os megas entraram antes de reenviar."
                tvAcao?.text = "Rever →"
            }
            cbPend > 0 -> {
                card.visibility = View.VISIBLE
                card.strokeColor = ContextCompat.getColor(this, R.color.syrex_warning)
                tvTit?.text = "⚠ $cbPend CALLBACK(S) POR ENTREGAR AO BOT"
                tvTit?.setTextColor(ContextCompat.getColor(this, R.color.syrex_warning))
                tvDet?.text = "O app vai reenviar automaticamente; toca para ver diagnóstico."
                tvAcao?.text = "Ver →"
            }
            baixoSim1 || baixoSim2 -> {
                card.visibility = View.VISIBLE
                card.strokeColor = ContextCompat.getColor(this, R.color.syrex_warning)
                val qual = listOfNotNull(
                    if (baixoSim1) "SIM1 (${Formatters.mb(mb1)})" else null,
                    if (baixoSim2) "SIM2 (${Formatters.mb(mb2)})" else null
                ).joinToString(" · ")
                tvTit?.text = "⚠ SALDO BAIXO"
                tvTit?.setTextColor(ContextCompat.getColor(this, R.color.syrex_warning))
                tvDet?.text = "$qual — recarrega antes do próximo pico."
                tvAcao?.text = "Saldos →"
            }
            else -> {
                card.visibility = View.GONE
            }
        }
    }

    private fun abrirAcaoAtencaoHome() {
        val acessOn = SyrexAccessibilityService.isEnabled()
        val indet = pedidos.todos().count { it.status == Pedido.Status.INDETERMINADO }
        val cbPend = com.meganet.syrex.util.CallbackQueue.tamanho()
        when {
            !acessOn -> {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            indet > 0 -> {
                filtroStatusPedido = STATUS_INDET
                chipFiltroStatusPedidos?.check(R.id.chipStatusIndet)
                mostrarAba(ABA_PEDIDOS)
            }
            cbPend > 0 -> {
                mostrarAba(ABA_DIAGNOSTICO)
            }
            else -> {
                mostrarAba(ABA_SALDOS)
            }
        }
    }

    private fun testarLigacaoBot(mostrarNoDiag: Boolean) {
        val btnSync = findViewById<MaterialButton>(R.id.btnSyncBot)
        val btnDiag = findViewById<MaterialButton>(R.id.btnDiagTestarBot)
        val tvPing = findViewById<TextView>(R.id.tvDiagPingResult)

        btnSync?.isEnabled = false
        btnDiag?.isEnabled = false
        if (mostrarNoDiag) {
            tvPing?.visibility = View.VISIBLE
            tvPing?.text = "…A enviar heartbeat de teste ao bot…"
            tvPing?.setTextColor(ContextCompat.getColor(this, R.color.syrex_info))
        }
        lifecycleScope.launch {
            val (ok, msg) = com.meganet.syrex.util.Heartbeat.forcarAgora(
                this@MainActivity, settings, contador, pedidos, filaLocal
            )
            btnSync?.isEnabled = true
            btnDiag?.isEnabled = true
            actualizarBotSyncUI()
            if (mostrarNoDiag) {
                tvPing?.visibility = View.VISIBLE
                tvPing?.text = if (ok) "✓ $msg" else "✕ $msg"
                tvPing?.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (ok) R.color.syrex_success else R.color.syrex_error)
                )
                actualizarDiagnosticoUI()
            }
            appendLog(if (ok) "» Sync Bot: $msg" else "⚠ Sync Bot: $msg")
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportarResumoDiario() {
        val hojeIni = inicioDoDia(0)
        val lista = pedidos.todos().filter { it.criadoEm >= hojeIni }
        val okList = lista.filter { it.status == Pedido.Status.OK }
        val errList = lista.filter { it.status == Pedido.Status.ERRO }
        val indetList = lista.filter { it.status == Pedido.Status.INDETERMINADO }
        val mbTotal = okList.sumOf { it.mb }
        val finalizados = okList.size + errList.size + indetList.size
        val taxa = if (finalizados > 0) (okList.size * 100 / finalizados) else 100
        val duracoes = okList.mapNotNull { p ->
            val d = p.concluidoEm - p.criadoEm
            if (p.concluidoEm > p.criadoEm && d in 500L..600_000L) d else null
        }
        val mediaTxt = if (duracoes.isNotEmpty()) Formatters.seg(duracoes.average()) else "—"
        val store = transferEngine.balanceStore()
        val b1 = store.get("1")
        val b2 = store.get("2")
        val dataHoje = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(java.util.Date())

        val resumo = buildString {
            appendLine("RESUMO DIÁRIO SYREX — $dataHoje")
            appendLine("Device: ${settings.deviceId}")
            appendLine("• Envios OK: ${okList.size} | Falhas: ${errList.size} | Indet.: ${indetList.size}")
            appendLine("• Taxa de sucesso: $taxa% | Tempo médio: $mediaTxt")
            appendLine("• Volume entregue: ${Formatters.mb(mbTotal)} (${Formatters.gb(mbTotal)})")
            appendLine("• SIM1: ${Formatters.mb(b1.mb)} · ${contador.countSim1()}/${contador.limiteSim1()} envios")
            appendLine("• SIM2: ${Formatters.mb(b2.mb)} · ${contador.countSim2()}/${contador.limiteSim2()} envios")
        }
        val cb = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("Resumo Diário Syrex", resumo))
        Toast.makeText(this, "Resumo diário copiado — cola no WhatsApp", Toast.LENGTH_LONG).show()
    }

    // ============================================================
    // v2.2 — ABA DIAGNÓSTICO (Checklist Visual + Bot Sync v3.5)
    // ============================================================
    private fun actualizarDiagnosticoUI() {
        val online = NetworkGate.isOnline
        val acessOn = SyrexAccessibilityService.isEnabled()
        val licOk = licenseManager.temLicencaValida()
        val motorOn = ExecutorService.isRunning
        val todos = pedidos.todos()
        val indeterminados = todos.filter { it.status == Pedido.Status.INDETERMINADO }
        val emProc = todos.filter {
            it.status == Pedido.Status.PROCESSANDO || it.status == Pedido.Status.INICIANDO
        }
        val pendentes = todos.count { it.status == Pedido.Status.PENDENTE }
        val cbPend = com.meganet.syrex.util.CallbackQueue.tamanho()
        val filaN = filaLocal.tamanho()
        val bat = bateriaPct()

        val (texto, corRes) = when {
            !online -> "Sem rede" to R.color.syrex_error
            !acessOn -> "Acessibilidade OFF" to R.color.syrex_warning
            !licOk -> "Licença inválida" to R.color.syrex_error
            emProc.isNotEmpty() -> "Há pedidos em processo" to R.color.syrex_warning
            indeterminados.isNotEmpty() -> "Há pedidos indeterminados" to R.color.syrex_warning
            cbPend > 0 -> "Há callbacks por entregar" to R.color.syrex_warning
            else -> "Sistema operacional" to R.color.syrex_success
        }
        val cor = ContextCompat.getColor(this, corRes)
        findViewById<TextView>(R.id.tvDiagStatus)?.apply {
            text = texto
            setTextColor(cor)
        }
        findViewById<View>(R.id.dotDiagStatus)?.setBackgroundColor(cor)

        val ck = { ok: Boolean -> if (ok) "✓" else "✕" }
        findViewById<TextView>(R.id.tvDiagResumo)?.text = buildString {
            appendLine("${ck(motorOn)} Motor: ${if (motorOn) "ACTIVO" else "DESLIGADO"}")
            appendLine("${ck(online)} Internet: ${if (online) "Online" else "Offline"}")
            appendLine("${ck(acessOn)} Acessibilidade: ${if (acessOn) "Activa" else "DESLIGADA"}")
            appendLine("${ck(licOk)} Licença: ${if (licOk) "Válida" else "Inválida"}")
            appendLine("• WebSocket: ${ExecutorService.wsEstado}")
            appendLine("• Heartbeat Bot: ${com.meganet.syrex.util.Heartbeat.resumoEstado()}")
            appendLine("• Bateria: ${if (bat != null) "$bat%" else "—"} · RAM: ${memoriaUso()}")
            appendLine("• Filas: $pendentes pendentes · ${emProc.size} em curso · $filaN local · $cbPend callbacks")
            append("• Device: ${settings.deviceId} (${android.os.Build.MODEL})")
        }

        findViewById<TextView>(R.id.tvDiagProblemas)?.text =
            if (indeterminados.isEmpty()) "✓ Nenhum problema aberto."
            else indeterminados.take(8).joinToString("\n") {
                val causa = com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(it.motivo).ifBlank { it.motivo }
                "• ${it.ref.take(18)}… · ${it.mb}MB · ${it.numero.takeLast(9)}${if (causa.isNotBlank()) "\n   ↳ $causa" else ""}"
            }

        findViewById<TextView>(R.id.tvDiagEmProcesso)?.text =
            if (emProc.isEmpty()) "Nenhum."
            else emProc.take(8).joinToString("\n") {
                "• ${it.ref.take(22)}…  ${it.status.name}  ${it.mb}MB"
            }
    }

    private fun exportarRelatorioDiagnostico() {
        actualizarDiagnosticoUI()
        val store = transferEngine.balanceStore()
        val b1 = store.get("1")
        val b2 = store.get("2")
        val todos = pedidos.todos()
        val hojeIni = inicioDoDia(0)
        val hojeList = todos.filter { it.criadoEm >= hojeIni }
        val okHoje = hojeList.count { it.status == Pedido.Status.OK }
        val errHoje = hojeList.count { it.status == Pedido.Status.ERRO }
        val duracoes = hojeList.mapNotNull { p ->
            val d = p.concluidoEm - p.criadoEm
            if (p.status == Pedido.Status.OK && p.concluidoEm > p.criadoEm && d in 500L..600_000L) d else null
        }
        val mediaTxt = if (duracoes.isNotEmpty()) Formatters.seg(duracoes.average()) else "—"
        val indeterminados = todos.filter { it.status == Pedido.Status.INDETERMINADO }
        val emProc = todos.filter {
            it.status == Pedido.Status.PROCESSANDO || it.status == Pedido.Status.INICIANDO
        }
        val rel = buildString {
            appendLine("RELATÓRIO DIAGNÓSTICO SYREX")
            appendLine("Hora: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(java.util.Date())}")
            appendLine("Device: ${settings.deviceId} · ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})")
            appendLine("Motor: ${if (ExecutorService.isRunning) "ON" else "OFF"} | Rede: ${if (NetworkGate.isOnline) "OK" else "OFF"} | Acessib.: ${if (SyrexAccessibilityService.isEnabled()) "ON" else "OFF"}")
            appendLine("Licença: ${if (licenseManager.temLicencaValida()) "OK" else "SEM"} | Bateria: ${bateriaPct() ?: -1}% | RAM: ${memoriaUso()}")
            appendLine("WS: ${ExecutorService.wsEstado} | Heartbeat: ${com.meganet.syrex.util.Heartbeat.resumoEstado()}")
            appendLine("Filas: local=${filaLocal.tamanho()} | callbacks=${com.meganet.syrex.util.CallbackQueue.tamanho()}")
            appendLine("Hoje: ${okHoje} OK / ${errHoje} falhas · Média: $mediaTxt")
            appendLine("SIM1: ${Formatters.mb(b1.mb)} | ${formatarMt(b1.mt)} | ${contador.countSim1()}/${contador.limiteSim1()}")
            appendLine("SIM2: ${Formatters.mb(b2.mb)} | ${formatarMt(b2.mt)} | ${contador.countSim2()}/${contador.limiteSim2()}")
            appendLine("Indeterminados: ${indeterminados.size}")
            indeterminados.take(10).forEach {
                val causa = com.meganet.syrex.util.ErrorTranslator.traduzirMotivoTexto(it.motivo).ifBlank { it.motivo }
                appendLine(" - ${it.ref} ${it.mb}MB ${it.numero} [$causa]")
            }
            appendLine("Em processo: ${emProc.size}")
            emProc.take(10).forEach {
                appendLine(" - ${it.ref} ${it.status.name} ${it.mb}MB")
            }
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Syrex Diagnóstico", rel))
        Toast.makeText(this, "Relatório completo copiado — cola no WhatsApp", Toast.LENGTH_LONG).show()
    }


}
