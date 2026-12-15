package com.meganet.syrex.remote

import android.content.Intent

/** Resultado do consentimento de captura de ecrã, guardado em memória.
 *  Serve de alternativa aos extras do Intent quando estes não chegam ao serviço. */
object RemoteSupportPending {
    @Volatile var code: Int = Int.MIN_VALUE
    @Volatile var data: Intent? = null

    fun set(resultCode: Int, resultData: Intent?) {
        code = resultCode
        data = resultData
    }

    fun clear() {
        code = Int.MIN_VALUE
        data = null
    }
}
