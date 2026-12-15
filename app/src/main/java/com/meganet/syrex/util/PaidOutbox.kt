package com.meganet.syrex.util

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Só refs pagas025: persistência síncrona, sem TTL/purge automático. */
object PaidOutbox {
    private lateinit var prefs: SharedPreferences
    fun owns(ref: String): Boolean = ref.startsWith("PX1-") || ref.startsWith("ALERTA_PX1-")
    fun init(context: Context) { prefs = context.applicationContext.getSharedPreferences("syrex_paid_outbox_025", Context.MODE_PRIVATE) }
    @Synchronized fun put(ref: String, body: JsonObject) {
        check(::prefs.isInitialized)
        check(prefs.edit().putString(ref, body.toString()).commit()) { "Falha ao guardar callback pago" }
    }
    @Synchronized fun remove(ref: String, expected: JsonObject) {
        if (prefs.getString(ref, null) != expected.toString()) return
        check(prefs.edit().remove(ref).commit()) { "Falha ao confirmar callback pago" }
    }
    @Synchronized fun pending(): List<Pair<String, JsonObject>> {
        if (!::prefs.isInitialized) return emptyList()
        return prefs.all.mapNotNull { (ref, raw) ->
            if (raw !is String) null else try { ref to JsonParser().parse(raw).asJsonObject } catch (_: Exception) { null }
        }
    }
    fun size(): Int = pending().size
}
