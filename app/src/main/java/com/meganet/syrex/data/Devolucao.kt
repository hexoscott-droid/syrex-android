package com.meganet.syrex.data

import com.google.gson.JsonObject
import com.meganet.syrex.model.Pedido

object Devolucao {
    // Não aceitar strings "true", números nem uma resposta antiga sem a flag.
    fun habilitada(json: JsonObject?): Boolean {
        val flag = json?.get("devolver_pedido") ?: return false
        return flag.isJsonPrimitive && flag.asJsonPrimitive.isBoolean && flag.asBoolean
    }

    fun segura(p: Pedido?, tentativa: Int, reentrega: Boolean): Boolean {
        if (tentativa != 1 || reentrega) return false
        if (p == null) return true
        if (p.tentativa != 1 || p.tentativas != 0 || p.processandoDesde != 0L ||
            p.concluidoEm != 0L || p.passoOndeFalhou != 0 || p.ultimoTextoEcra.isNotBlank() ||
            p.respostaOperadora.isNotBlank() || p.erroTexto.isNotBlank() || p.ultimoMotivo.isNotBlank() ||
            p.motivo.startsWith("parcial_") || p.motivo.startsWith("mb_reduzido_")) return false
        return when (p.status) {
            Pedido.Status.PENDENTE -> p.motivo.isBlank() || p.motivo == PedidoStore.MOTIVO_RETOMAR ||
                p.motivo == "reset_diario" || p.motivo.startsWith("aguarda_pausa_")
            Pedido.Status.AGUARDA_CREDITO, Pedido.Status.AGUARDA_LIMITE -> true
            else -> false
        }
    }
}
