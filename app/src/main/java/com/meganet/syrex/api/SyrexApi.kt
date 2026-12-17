package com.meganet.syrex.api

import com.google.gson.JsonObject
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * Contrato alinhado ao bot MegaNet (macro / webhook).
 * token vai no BODY (não só no header).
 */
interface SyrexApi {
    @POST("api/executor/autorizar")
    suspend fun autorizar(@Body body: JsonObject): Response<JsonObject>


    /** App pede o próximo job para este device */
    @POST("api/executor/next")
    suspend fun next(@Body body: JsonObject): Response<JsonObject>

    /** App devolve resultado (igual espírito do macro → /webhook/transferiste) */
    @POST("webhook/transferiste")
    suspend fun transferiste(@Body body: JsonObject): Response<JsonObject>

    /** App valida código de licença com o bot */
    @POST("api/licenca/validar")
    suspend fun validarLicenca(@Body body: JsonObject): Response<JsonObject>

    /**
     * Estado real da licença (SYNTRA) por device/tenant.
     * Query: ?deviceId=DEV-XXX&tenantId=<conta>
     * Resp: { ok, active, licenca_ate, clienteId, tenantId, motivo }
     */
    @GET("api/licenca/status")
    suspend fun licencaStatus(
        @Query("deviceId") deviceId: String,
        @Query("tenantId") tenantId: String,
        @retrofit2.http.Header("Authorization") authorization: String? = null
    ): Response<JsonObject>

    // ═════════════════════════════════════════════
    // Emparelhamento Syrex (device ↔ grupo / fila)
    // ═════════════════════════════════════════════

    /**
     * Activa um código GRP-… / FILA-… → liga este device ao grupo/fila.
     * Body: { token, device_id, codigo }
     * Resp: { ok, device_id, tipo, alvo, message } | { ok:false, error }
     */
    @POST("api/syrex/emparelhar")
    suspend fun emparelhar(@Body body: JsonObject): Response<JsonObject>

    /**
     * Remove o vínculo deste device (server-side).
     * Body: { token, device_id }
     * Resp: { ok, device_id, alvo } | { ok:false, error }
     */
    @POST("api/syrex/desemparelhar")
    suspend fun desemparelhar(@Body body: JsonObject): Response<JsonObject>

    /**
     * Consulta o vínculo actual.
     * Query: ?device_id=DEV-XXX
     * Resp: { ok, device_id, allowed, reason, vinculos:[{tipo, alvo, ligadoEm, origem}] }
     */
    @GET("api/syrex/vinculo")
    suspend fun vinculo(@Query("device_id") deviceId: String, @retrofit2.http.Header("Authorization") authorization: String): Response<JsonObject>

    /** v2.4 — heartbeat periódico (60s) */
    @POST("api/syrex/heartbeat")
    suspend fun heartbeat(@Body body: JsonObject): Response<JsonObject>

    /** Versão publicada do app (atualização dentro do app) — sem token. */
    @GET("api/app/versao")
    suspend fun appVersao(): Response<JsonObject>
}
