package com.meganet.syrex.ui

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.meganet.syrex.R
import com.meganet.syrex.intelligence.AdaptiveReceiverManager
import com.meganet.syrex.intelligence.AdaptiveTimeoutEngine
import com.meganet.syrex.intelligence.FailurePreventionEngine
import com.meganet.syrex.intelligence.NetworkIntelligence
import com.meganet.syrex.service.ExecutorService
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.Heartbeat

/**
 * Painel "Syrex Intelligence" — só leitura sobre dados que já existem.
 * Não altera o motor, a sincronia nem o heartbeat.
 */
class IntelligenceActivity : AppCompatActivity() {

    private lateinit var settings: SyrexSettings
    private lateinit var tvUssd: TextView
    private lateinit var tvRede: TextView
    private lateinit var tvCanais: TextView
    private lateinit var tvFalhas: TextView
    private lateinit var tvSync: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_intelligence)

        settings = SyrexSettings(this)
        tvUssd = findViewById(R.id.tvIntelUssd)
        tvRede = findViewById(R.id.tvIntelRede)
        tvCanais = findViewById(R.id.tvIntelCanais)
        tvFalhas = findViewById(R.id.tvIntelFalhas)
        tvSync = findViewById(R.id.tvIntelSync)

        findViewById<TextView>(R.id.btnVoltarIntelligence).setOnClickListener { finish() }
        findViewById<TextView>(R.id.btnAtualizarIntelligence).setOnClickListener { carregar() }

        carregar()
    }

    override fun onResume() {
        super.onResume()
        carregar()
    }

    private fun carregar() {
        tvUssd.text = buildString {
            append("Timeout manual base: ").append(settings.ussdTimeoutSeg).append("s\n")
            append(AdaptiveTimeoutEngine.resumo(this@IntelligenceActivity))
        }

        tvRede.text = NetworkIntelligence.resumo(this@IntelligenceActivity)

        val modo = when (settings.modoEntrega) {
            SyrexSettings.ENTREGA_WS -> "Só WebSocket"
            SyrexSettings.ENTREGA_POLL -> "Só Poll"
            else -> "Automático (WS + poll)"
        }
        val preferido = AdaptiveReceiverManager.canalPreferido(
            settings.usaWebSocket(),
            AdaptiveReceiverManager.wsOnline,
            settings.usaPoll()
        )
        tvCanais.text = "Canal preferido: $preferido\n" +
            AdaptiveReceiverManager.resumo(
                this,
                ExecutorService.wsEstado,
                modo
            )

        tvFalhas.text = FailurePreventionEngine.resumo(this)

        val motor = if (ExecutorService.isRunning) "Ligado" else "Parado"
        tvSync.text = buildString {
            append("Motor: ").append(motor).append('\n')
            append("Heartbeat: ").append(Heartbeat.resumoEstado()).append('\n')
            append("WorkManager: sincronização periódica a cada 15 min (só com rede)\n")
            append("Long polling: indisponível (precisa de endpoint no servidor).")
        }
    }
}
