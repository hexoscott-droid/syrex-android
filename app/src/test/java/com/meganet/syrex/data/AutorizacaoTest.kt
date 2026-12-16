package com.meganet.syrex.data

import com.google.gson.JsonObject
import com.meganet.syrex.data.Autorizacao.Decisao.*
import org.junit.Assert.assertEquals
import org.junit.Test

class AutorizacaoTest {
    private val req = JsonObject().apply {
        addProperty("ref", "JOB_X")
        addProperty("request_id", "N1")
        addProperty("device_id", "A")
        addProperty("assignment_id", "A1")
        addProperty("fase", "INICIAR")
    }
    private val resp = req.deepCopy().apply {
        addProperty("ok", true)
        addProperty("decisao", "EXECUTAR")
        addProperty("execution_id", "E1")
        addProperty("validade_segundos", 15)
    }

    @Test fun exigeRespostaCompletaERecente() {
        assertEquals(EXECUTAR, Autorizacao.decidir(req, resp, 300))
        assertEquals(AGUARDAR, Autorizacao.decidir(req, null, 0))
        assertEquals(AGUARDAR, Autorizacao.decidir(req, resp, 15000))
        for (campo in listOf("ok", "ref", "device_id", "request_id", "assignment_id", "execution_id", "validade_segundos", "decisao")) {
            val incompleta = resp.deepCopy().also { it.remove(campo) }
            assertEquals(campo, AGUARDAR, Autorizacao.decidir(req, incompleta, 100))
        }
    }

    @Test fun rejeitaTrocaDeTelefoneAtribuicaoOuRespostaAntiga() {
        for (campo in listOf("ref", "device_id", "assignment_id", "request_id")) {
            val antiga = resp.deepCopy().apply { addProperty(campo, "outro") }
            assertEquals(campo, AGUARDAR, Autorizacao.decidir(req, antiga, 0))
        }
        resp.addProperty("ok", "true")
        assertEquals(AGUARDAR, Autorizacao.decidir(req, resp, 0))
    }

    @Test fun consultaNaoPermiteExecutarMesmoComOk() {
        req.addProperty("fase", "CONSULTAR")
        assertEquals(AGUARDAR, Autorizacao.decidir(req, resp, 0))
        resp.addProperty("decisao", "PREPARAR")
        assertEquals(PREPARAR, Autorizacao.decidir(req, resp, 0))
        resp.addProperty("decisao", "AGUARDAR")
        assertEquals(AGUARDAR, Autorizacao.decidir(req, resp, 0))
        resp.addProperty("decisao", "NAO_EXECUTAR")
        assertEquals(DESCARTAR, Autorizacao.decidir(req, resp, 0))
    }

    @Test fun splitExigeMesmaExecucao() {
        req.addProperty("execution_id", "E2")
        assertEquals(AGUARDAR, Autorizacao.decidir(req, resp, 0))
        resp.addProperty("execution_id", "E2")
        assertEquals(EXECUTAR, Autorizacao.decidir(req, resp, 0))
    }
}
