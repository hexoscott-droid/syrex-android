package com.meganet.syrex.util

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.meganet.syrex.ussd.SyrexAccessibilityService

/**
 * Helpers de permissões:
 *  - Verificar estado (✓/✗)
 *  - Abrir ecrãs específicos das Definições do Android
 */
object PermissionsHelper {

    data class Estado(
        val telefone: Boolean,
        val sms: Boolean,
        val notificacoes: Boolean,
        val acessibilidade: Boolean,
        val overlay: Boolean
    )

    // ============================================================
    // VERIFICAÇÕES
    // ============================================================

    fun temTelefone(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun temSms(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun temNotificacoes(context: Context): Boolean {
        // A partir do Android 13 (API 33) precisa de permissão explícita
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun temAcessibilidade(): Boolean {
        return SyrexAccessibilityService.isEnabled()
    }

    fun temOverlay(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    fun estado(context: Context): Estado = Estado(
        telefone = temTelefone(context),
        sms = temSms(context),
        notificacoes = temNotificacoes(context),
        acessibilidade = temAcessibilidade(),
        overlay = temOverlay(context)
    )

    // ============================================================
    // ATALHOS PARA DEFINIÇÕES DO ANDROID
    // ============================================================

    /**
     * Abre Definições → Acessibilidade.
     */
    fun abrirAcessibilidade(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        } catch (_: Exception) {
            abrirDetalhesApp(context)
        }
    }

    /**
     * Abre Definições → Bateria (otimização).
     */
    fun abrirBateria(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        } catch (_: Exception) {
            abrirDetalhesApp(context)
        }
    }

    /**
     * Abre Definições → Permissões do Syrex.
     */
    fun abrirDetalhesApp(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        } catch (_: Exception) {
            // fallback silencioso
        }
    }

    /**
     * Abre Definições → Sobre o telefone.
     */
    fun abrirSobreTelefone(context: Context) {
        try {
            context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        } catch (_: Exception) {
            abrirDetalhesApp(context)
        }
    }
}
