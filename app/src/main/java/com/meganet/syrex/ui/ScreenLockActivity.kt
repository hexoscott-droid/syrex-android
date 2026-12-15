package com.meganet.syrex.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import com.meganet.syrex.R
import com.meganet.syrex.settings.SyrexSettings

class ScreenLockActivity : Activity() {

    companion object {
        private const val TAG = "ScreenLock"
        const val ACTION_UNLOCK_FROM_BOT = "com.meganet.syrex.action.UNLOCK_FROM_BOT"

        @Volatile
        var isAtivo: Boolean = false
            private set

        fun iniciar(context: Context) {
            val i = Intent(context, ScreenLockActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
            }
            context.startActivity(i)
        }

        fun terminar(context: Context) {
            context.sendBroadcast(Intent(ACTION_UNLOCK_FROM_BOT).apply {
                setPackage(context.packageName)
            })
        }
    }

    private lateinit var settings: SyrexSettings
    private lateinit var pinInput: EditText
    private lateinit var msg: TextView
    private lateinit var btnUnlock: Button
    private var tentativas = 0
    private var receiverRegistado = false

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_UNLOCK_FROM_BOT) {
                Log.i(TAG, "Desbloqueio remoto recebido do bot — a fechar ScreenLock")
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SyrexSettings(this)

        // C13: nunca bloquear o telemóvel se não existir PIN configurado
        if (!settings.temPinLock()) {
            Log.w(TAG, "ScreenLock abortado — nenhum PIN configurado")
            finish()
            return
        }

        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(ACTION_UNLOCK_FROM_BOT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistado = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        // FLAG_SECURE removido — screenshots permitidos
setContentView(R.layout.activity_screen_lock)
        pinInput = findViewById(R.id.pin_input)
        msg = findViewById(R.id.msg)
        btnUnlock = findViewById(R.id.btn_desbloquear)
        btnUnlock.setOnClickListener { tentarDesbloquear() }

        isAtivo = true
        Log.i(TAG, "ScreenLock activo")
    }

    override fun onResume() {
        super.onResume()
        isAtivo = true
    }

    override fun onPause() {
        super.onPause()
        isAtivo = false
    }

    override fun onBackPressed() {
        // Bloqueia — só desbloqueia com PIN
    }

    private fun tentarDesbloquear() {
        val pin = pinInput.text.toString().trim()
        if (pin.isEmpty()) return
        tentativas++
        if (settings.verificarPinLock(pin)) {
            Log.i(TAG, "PIN correcto — desbloqueado")
            pinInput.text.clear()
            finish()
        } else {
            if (tentativas >= 5) {
                msg.text = "Demasiadas tentativas. Aguarda 30s."
                pinInput.isEnabled = false
                btnUnlock.isEnabled = false
                pinInput.postDelayed({
                    tentativas = 0
                    pinInput.isEnabled = true
                    btnUnlock.isEnabled = true
                    msg.text = "Introduz o PIN"
                }, 30_000L)
            } else {
                msg.text = "PIN incorrecto (${tentativas}/5)"
            }
            pinInput.text.clear()
        }
    }

    override fun onDestroy() {
        if (receiverRegistado) {
            try { unregisterReceiver(unlockReceiver) } catch (_: Exception) {}
            receiverRegistado = false
        }
        isAtivo = false
        Log.i(TAG, "ScreenLock destruído")
        super.onDestroy()
    }
}