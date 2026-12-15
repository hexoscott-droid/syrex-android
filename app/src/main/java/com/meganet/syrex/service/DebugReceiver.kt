package com.meganet.syrex.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.meganet.syrex.data.FilaLocalStore
import org.json.JSONObject

/**
 * Receiver de testes E2E — só funciona em builds DEBUG.
 * Injeta pedidos na FilaLocalStore via broadcast (evita cache de SharedPreferences).
 *
 * Uso:
 *   adb shell am broadcast -a com.meganet.syrex.DEBUG_INJECT_PEDIDO \
 *     --es ref TEST_123 --es numero 840000000 --ei mb 100 --es sim 1
 */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Só funciona em builds debug (app debuggable)
        val isDebug = (context.applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!isDebug) {
            Log.w("DebugReceiver", "ignorado — build RELEASE")
            return
        }

        val action = intent.action ?: return

        when (action) {
            "com.meganet.syrex.DEBUG_INJECT_PEDIDO" -> {
                val ref = intent.getStringExtra("ref") ?: run {
                    Log.e("DebugReceiver", "ref em falta")
                    return
                }
                val numero = intent.getStringExtra("numero") ?: "840000000"
                val mb = intent.getIntExtra("mb", 100)
                val sim = intent.getStringExtra("sim") ?: "1"

                val json = JSONObject().apply {
                    put("acao", "transferir")  // OBRIGATÓRIO — processarPedidoJson rejeita sem isto
                    put("ref", ref)
                    put("numero", numero)
                    put("mb", mb)
                    put("sim", sim)
                    put("tentativa", 1)
                    put("tipoPacote", intent.getStringExtra("tipoPacote") ?: "DIARIO")
                    put("produtoId", "")
                    put("precoMT", 0)
                }

                val fila = FilaLocalStore(context)
                val adicionado = fila.adicionar(json.toString())
                Log.i("DebugReceiver", "inject ref=$ref numero=$numero mb=$mb added=$adicionado fila=${fila.tamanho()}")
                android.util.Log.i("SyrexLog", "DEBUG inject pedido ref=$ref added=$adicionado fila=${fila.tamanho()}")
            }

            "com.meganet.syrex.DEBUG_CLEAR_FILA" -> {
                val fila = FilaLocalStore(context)
                fila.limpar()
                Log.i("DebugReceiver", "fila limpa")
            }

            "com.meganet.syrex.DEBUG_DUMP_FILA" -> {
                val fila = FilaLocalStore(context)
                Log.i("DebugReceiver", "fila dump: tamanho=${fila.tamanho()}")
                fila.listarJson().forEachIndexed { i, json ->
                    Log.i("DebugReceiver", "  [$i] $json")
                }
            }
        }
    }
}
