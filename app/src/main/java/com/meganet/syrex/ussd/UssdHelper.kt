package com.meganet.syrex.ussd

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

@SuppressLint("MissingPermission") // Permissão verificada em hasCallPermission() em todos os pontos
object UssdHelper {

    fun hasCallPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) ==
                PackageManager.PERMISSION_GRANTED
    }

    /** Usado pelo TransferEngine — sempre diálogo VISÍVEL */
    fun sendUssdSync(context: Context, code: String, sim: String = "1"): Boolean {
        val slot = if (sim == "2") 1 else 0
        return sendUssdVisible(context, code, simSlot = slot)
    }

    fun sendUssdVisible(context: Context, code: String, simSlot: Int = 0): Boolean {
        if (!hasCallPermission(context)) {
            Log.e("UssdHelper", "Sem permissão CALL_PHONE para discar $code")
            return false
        }
        val encoded = code.replace("#", Uri.encode("#"))
        val uri = Uri.parse("tel:$encoded")
        val handle = getHandle(context, simSlot)

        // Android 10-14 pode bloquear silenciosamente startActivity(ACTION_CALL) em background.
        // TelecomManager.placeCall() usa CALL_PHONE diretamente e abre o diálogo USSD mesmo em background.
        try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            if (telecom != null) {
                val extras = Bundle().apply {
                    if (handle != null) {
                        putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                    }
                    putInt("com.android.phone.extra.slot", simSlot)
                }
                telecom.placeCall(uri, extras)
                Log.i("UssdHelper", "placeCall OK: $code (slot=$simSlot handle=${handle != null})")
                return true
            }
        } catch (e: Exception) {
            Log.w("UssdHelper", "placeCall falhou ($code): ${e.message} — fallback ACTION_CALL")
        }

        return try {
            val intent = Intent(Intent.ACTION_CALL, uri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                putExtra("com.android.phone.extra.slot", simSlot)
                if (handle != null) {
                    putExtra("android.telecom.extra.PHONE_ACCOUNT_HANDLE", handle)
                }
            }
            context.startActivity(intent)
            Log.i("UssdHelper", "ACTION_CALL OK: $code (slot=$simSlot)")
            true
        } catch (e: Exception) {
            Log.e("UssdHelper", "ACTION_CALL falhou ($code): ${e.message}")
            sendUssdViaDialer(context, code)
        }
    }

    fun sendUssdViaDialer(context: Context, code: String): Boolean {
        return try {
            val encoded = code.replace("#", Uri.encode("#"))
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$encoded")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun sendUssdSilent(
        context: Context,
        code: String,
        callback: (ok: Boolean, response: String) -> Unit
    ) {
        val main = Handler(Looper.getMainLooper())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            sendUssdVisible(context, code)
            main.post { callback(false, "API silenciosa indisponível") }
            return
        }
        if (!hasCallPermission(context)) {
            main.post { callback(false, "sem permissão CALL_PHONE") }
            return
        }
        try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            tm.sendUssdRequest(code, object : TelephonyManager.UssdResponseCallback() {
                override fun onReceiveUssdResponse(
                    telephonyManager: TelephonyManager,
                    request: String,
                    response: CharSequence
                ) {
                    main.post { callback(true, response.toString()) }
                }

                override fun onReceiveUssdResponseFailed(
                    telephonyManager: TelephonyManager,
                    request: String,
                    failureCode: Int
                ) {
                    main.post { callback(false, "falha código $failureCode") }
                }
            }, main)
        } catch (e: Exception) {
            main.post { callback(false, e.message ?: "erro") }
        }
    }

    fun sendUssd(
        context: Context,
        code: String,
        callback: (ok: Boolean, message: String) -> Unit
    ) {
        val ok = sendUssdVisible(context, code)
        callback(ok, if (ok) "USSD visível: $code" else "Falha USSD")
    }

    private fun getHandle(context: Context, slot: Int): PhoneAccountHandle? {
        return try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            val list = telecom.callCapablePhoneAccounts ?: return null
            if (list.isEmpty()) return null

            // 1) Tenta mapear pelo slot físico via SubscriptionManager (fiável em Dual-SIM e SIM2 isolado)
            try {
                val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE)
                    as? SubscriptionManager
                val subInfo = sm?.getActiveSubscriptionInfoForSimSlotIndex(slot)
                if (subInfo != null) {
                    val subIdStr = subInfo.subscriptionId.toString()
                    val iccId = subInfo.iccId?.takeIf { it.isNotBlank() }
                    val exact = list.firstOrNull { h ->
                        val hid = h.id ?: ""
                        hid == subIdStr ||
                            (iccId != null && hid.contains(iccId, ignoreCase = true))
                    }
                    if (exact != null) return exact
                }
            } catch (_: SecurityException) {
                // Sem READ_PHONE_STATE → cai no fallback por índice
            } catch (_: Exception) {
                // Fallback por índice
            }

            // 2) Fallback por índice na lista de contas capazes de chamada
            if (slot in list.indices) list[slot] else null
        } catch (_: Exception) {
            null
        }
    }
}
