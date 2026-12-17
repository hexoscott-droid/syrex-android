package com.meganet.syrex.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Informação sobre o app + telemóvel.
 * Usado no ecrã "Sobre" das Definições.
 *
 * A versão é lida via PackageManager (não usa BuildConfig).
 */
object AppInfo {

    /**
     * Versão do app (lida do AndroidManifest via PackageManager).
     */
    fun versaoApp(context: Context): String {
        return try {
            val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
            pkg.versionName ?: "0.0.0"
        } catch (_: PackageManager.NameNotFoundException) {
            "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }
    }

    fun versaoAndroid(): String = Build.VERSION.RELEASE ?: "?"

    fun sdkAndroid(): Int = Build.VERSION.SDK_INT

    fun modelo(): String {
        val fabricante = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val modelo = Build.MODEL
        return "$fabricante $modelo"
    }

    fun autor(): String = "S.R.C"

    fun versaoCompleta(context: Context): String {
        return "Syrex ${versaoApp(context)} · Android ${versaoAndroid()} (SDK ${sdkAndroid()})"
    }

    fun deviceDescricao(context: Context): String {
        return "Syrex ${versaoApp(context)} | ${modelo()} | Android ${versaoAndroid()} (SDK ${sdkAndroid()})"
    }
}
