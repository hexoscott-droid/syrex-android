// app/src/main/java/com/meganet/syrex/util/CacheSync.kt
package com.meganet.syrex.util

import android.content.Context
import android.util.Log
import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.settings.SyrexSettings

/**
 * Sincronização centralizada de caches (saldos/contadores/limites) com o bot.
 *
 * Sempre que um cache muda (saldo MB/MT, contador, limite), o app deve enviar
 * um heartbeat com o estado completo (SIM1 + SIM2) para o bot libertar
 * bloqueios de devolução quando o recurso se repõe.
 *
 * Os stores chamam [notificar] nas suas mutações; [registrar] guarda o último
 * Context para que stores sem Context (ex.: ContadorStore) possam disparar.
 */
object CacheSync {

    private const val TAG = "SyrexCacheSync"

    @Volatile private var lastContext: Context? = null

    fun registrar(ctx: Context) {
        lastContext = ctx.applicationContext
    }

    /**
     * Dispara um heartbeat não bloqueante com o estado completo dos caches.
     * Usa [ctx] se fornecido, senão o último Context registado.
     */
    fun notificar(ctx: Context? = null) {
        val c = (ctx ?: lastContext)?.applicationContext ?: return
        registrar(c)
        try {
            val s = SyrexSettings(c)
            val contador = ContadorStore(s)
            val pedidos = PedidoStore(c)
            val fila = FilaLocalStore(c)
            Heartbeat.enviarAgora(c, s, contador, pedidos, fila, "saldo")
        } catch (e: Exception) {
            Log.w(TAG, "notificar: ${e.message}")
        }
    }
}
