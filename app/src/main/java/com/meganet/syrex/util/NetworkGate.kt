
package com.meganet.syrex.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fonte única de verdade sobre conectividade de dados.
 *
 * - Regista callbacks de rede do sistema
 * - Expõe [isOnline]
 * - Permite aguardar rede (pós-USSD) sem retries cegos
 */
object NetworkGate {

    private const val TAG = "SyrexNet"

    enum class Estado {
        ONLINE,
        OFFLINE,
        DESCONHECIDO
    }

    @Volatile
    private var estado: Estado = Estado.DESCONHECIDO

    private val initialized = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var connectivity: ConnectivityManager? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val listeners = CopyOnWriteArrayList<(Estado) -> Unit>()

    val isOnline: Boolean
        get() = when (estado) {
            Estado.ONLINE -> true
            Estado.OFFLINE -> false
            Estado.DESCONHECIDO -> probeNow()
        }

    val estadoAtual: Estado
        get() = if (estado == Estado.DESCONHECIDO) {
            if (probeNow()) Estado.ONLINE else Estado.OFFLINE
        } else {
            estado
        }

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) {
            // Já inicializado: actualiza o estado atual.
            refresh()
            return
        }

        appContext = context.applicationContext

        connectivity = appContext?.getSystemService(
            Context.CONNECTIVITY_SERVICE
        ) as? ConnectivityManager

        if (connectivity == null) {
            initialized.set(false)
            Log.e(TAG, "Não foi possível obter ConnectivityManager")
            SyrexLog.e("NET", "ConnectivityManager indisponível")
            return
        }

        refresh()
        registarCallback()

        Log.i(TAG, "init estado=$estado")
        SyrexLog.i("NET", "init $estado")
    }

    fun addListener(listener: (Estado) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (Estado) -> Unit) {
        listeners.remove(listener)
    }

    /** Snapshot imediato da conectividade, útil antes de HTTP. */
    fun refresh(): Boolean {
        val online = probeNow()
        setEstado(if (online) Estado.ONLINE else Estado.OFFLINE)
        return online
    }

    /**
     * Espera até existir uma rede disponível ou até atingir [timeoutMs].
     *
     * Usar apenas em coroutine ou thread de background.
     * Não chamar na thread principal.
     */
    fun awaitOnline(
        timeoutMs: Long = 120_000L,
        pollEveryMs: Long = 1_500L
    ): Boolean {
        if (isOnline) return true

        if (timeoutMs <= 0L) return isOnline

        val intervalo = pollEveryMs.coerceAtLeast(100L)
        val deadline = System.currentTimeMillis() + timeoutMs

        while (System.currentTimeMillis() < deadline) {
            if (Thread.currentThread().isInterrupted) {
                return false
            }

            if (refresh()) return true

            val restante = deadline - System.currentTimeMillis()
            if (restante <= 0L) break

            try {
                Thread.sleep(minOf(intervalo, restante))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }

        return refresh()
    }

    // -------------------------------------------------------------------------
    // Verificação de conectividade
    // -------------------------------------------------------------------------

    private fun probeNow(): Boolean {
        val cm = connectivity ?: return false

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val network = cm.activeNetwork ?: return false

                val capabilities = cm.getNetworkCapabilities(network)
                    ?: return false

                val hasInternet = capabilities.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET
                )

                val validated = capabilities.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED
                )

                /*
                 * Mantém o comportamento anterior do Syrex:
                 * durante transições de rede, aceita uma rede com
                 * capacidade INTERNET e transporte celular ou Wi-Fi,
                 * mesmo que ainda não esteja validada.
                 *
                 * Isto indica disponibilidade provável da rede,
                 * não garante que o servidor esteja acessível.
                 */
                val isCellularOrWifi =
                    capabilities.hasTransport(
                        NetworkCapabilities.TRANSPORT_CELLULAR
                    ) ||
                    capabilities.hasTransport(
                        NetworkCapabilities.TRANSPORT_WIFI
                    )

                hasInternet && (validated || isCellularOrWifi)
            } else {
                @Suppress("DEPRECATION")
                val networkInfo = cm.activeNetworkInfo

                @Suppress("DEPRECATION")
                networkInfo?.isConnected == true
            }
        } catch (e: Exception) {
            Log.w(TAG, "probe: ${e.message}")
            false
        }
    }

    // -------------------------------------------------------------------------
    // Monitorização de alterações de rede
    // -------------------------------------------------------------------------

    private fun registarCallback() {
        val cm = connectivity ?: return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {

                        override fun onAvailable(network: Network) {
                            // Pequeno atraso para permitir a estabilização
                            // da rede após uma mudança ou operação USSD.
                            mainHandler.postDelayed({
                                atualizarEstadoDaRede()
                            }, 800L)
                        }

                        override fun onLost(network: Network) {
                            mainHandler.post {
                                atualizarEstadoDaRede()
                            }
                        }

                        override fun onCapabilitiesChanged(
                            network: Network,
                            networkCapabilities: NetworkCapabilities
                        ) {
                            mainHandler.post {
                                atualizarEstadoDaRede()
                            }
                        }
                    }
                )
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(
                        NetworkCapabilities.NET_CAPABILITY_INTERNET
                    )
                    .build()

                cm.registerNetworkCallback(
                    request,
                    object : ConnectivityManager.NetworkCallback() {

                        override fun onAvailable(network: Network) {
                            mainHandler.postDelayed({
                                atualizarEstadoDaRede()
                            }, 800L)
                        }

                        override fun onLost(network: Network) {
                            mainHandler.post {
                                atualizarEstadoDaRede()
                            }
                        }

                        override fun onCapabilitiesChanged(
                            network: Network,
                            networkCapabilities: NetworkCapabilities
                        ) {
                            mainHandler.post {
                                atualizarEstadoDaRede()
                            }
                        }
                    }
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "registerNetworkCallback: ${e.message}")
            SyrexLog.e("NET", "Falha ao registar callback: ${e.message}")
        }
    }

    private fun atualizarEstadoDaRede() {
        val online = probeNow()
        setEstado(if (online) Estado.ONLINE else Estado.OFFLINE)
    }

    // -------------------------------------------------------------------------
    // Publicação do estado
    // -------------------------------------------------------------------------

    private fun setEstado(novo: Estado) {
        if (estado == novo) return

        val antigo = estado
        estado = novo

        Log.i(TAG, "$antigo → $novo")
        SyrexLog.i("NET", "$antigo → $novo")

        for (listener in listeners) {
            try {
                listener(novo)
            } catch (e: Exception) {
                Log.w(TAG, "Erro num listener: ${e.message}")
            }
        }
    }
}

