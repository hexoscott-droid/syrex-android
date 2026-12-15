package com.meganet.syrex.util

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.meganet.syrex.settings.SyrexSettings
import java.security.MessageDigest
import java.util.UUID

object DeviceId {

    private const val TAG = "SyrexDeviceId"
    private const val PREFIX = "DEV-"

    @SuppressLint("HardwareIds")
    fun ensure(context: Context, settings: SyrexSettings) {
        if (settings.deviceId.isNotBlank()) {
            return
        }

        val androidId = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        } catch (e: Exception) {
            null
        }

        val deviceId = if (!androidId.isNullOrBlank() && androidId != "9774d56d682e549c") {
            val hash = sha256("SyrexSalt-$androidId").take(8).uppercase()
            "$PREFIX$hash"
        } else {
            val hash = UUID.randomUUID().toString().replace("-", "").take(8).uppercase()
            "$PREFIX$hash"
        }

        settings.deviceId = deviceId
        settings.androidId = androidId ?: ""
        Log.i(TAG, "Novo device_id gerado: $deviceId")
    }

    fun atual(settings: SyrexSettings): String {
        val id = settings.deviceId
        if (id.isNotBlank()) return id
        Log.w(TAG, "deviceId vazio — ensure() não foi chamado?")
        return "DEV-UNKNOWN"
    }

    private fun sha256(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
