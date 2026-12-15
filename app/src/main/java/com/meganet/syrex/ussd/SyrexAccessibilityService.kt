package com.meganet.syrex.ussd

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Path
import android.view.MotionEvent
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SyrexAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "SyrexA11y"

        @Volatile var lastScreenText: String = ""
            private set
        @Volatile var lastScreenAt: Long = 0L
            private set
        @Volatile var lastScreenPackage: String = ""
            private set
        @Volatile var lastEventPackage: String = ""
            private set
        @Volatile var isServiceEnabled: Boolean = false
            private set

        private val textListeners = CopyOnWriteArrayList<(String) -> Unit>()
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile private var instance: SyrexAccessibilityService? = null

        fun isEnabled(): Boolean = isServiceEnabled

        /** Limpa o texto em cache antes de iniciar novo USSD (evita ler ecrã antigo). */
        fun limparUltimoTexto() {
            lastScreenText = ""
            lastScreenPackage = ""
            lastScreenAt = 0L
        }

        fun addTextListener(listener: (String) -> Unit) {
            textListeners.add(listener)
        }

        fun removeTextListener(listener: (String) -> Unit) {
            textListeners.remove(listener)
        }

        // ============================================================
        // MÉTODOS PÚBLICOS — chamados de qualquer thread
        // ============================================================

        /**
         * SÓ cola o valor no campo editável. NÃO clica em Enviar.
         *
         * Confirmação é síncrona: após ACTION_SET_TEXT, faz node.refresh()
         * e lê node.text imediatamente. Devolve true se o campo contém o valor.
         */
        fun apenasColar(value: String): Boolean {
            val service = instance ?: return false
            return service.performApenasColar(value)
        }

        /**
         * SÓ clica no botão Enviar/OK. NÃO cola nada.
         */
        fun clicarEnviar(): Boolean {
            val service = instance ?: return false
            val candidates = listOf(
                "Enviar", "Send", "OK", "Ok", "Confirmar",
                "Confirm", "Sim", "Yes", "Continuar", "Next"
            )
            for (t in candidates) {
                if (service.performClickByText(t)) return true
            }
            return false
        }

        /**
         * Cola e clica (legacy — mantido para compatibilidade).
         * NÃO usar em código novo — separar apenasColar + clicarEnviar.
         */
        fun setFieldAndSend(value: String): Boolean {
            if (!apenasColar(value)) return false
            return clicarEnviar()
        }

        fun clickNodeContaining(text: String): Boolean {
            val service = instance ?: return false
            return service.performClickByText(text)
        }

        fun clickConfirm(): Boolean = clicarEnviar()

        fun clickCancel(): Boolean {
            val service = instance ?: return false
            val candidates = listOf("Cancelar", "Cancel", "Não", "No", "Voltar")
            for (t in candidates) {
                if (service.performClickByText(t)) return true
            }
            return false
        }

        // ============================================================
        // REMOTE SUPPORT — gestos/toques remotos
        // ============================================================
        fun dispatchTap(px: Float, py: Float): Boolean {
            val service = instance ?: return false
            return service.performTap(px, py)
        }

        fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean {
            val service = instance ?: return false
            return service.performSwipe(x1, y1, x2, y2, durationMs)
        }

        fun dispatchGlobal(action: Int): Boolean {
            val service = instance ?: return false
            return service.performGlobalAction(action)
        }

        fun screenWidth(): Int = instance?.resources?.displayMetrics?.widthPixels ?: 0
        fun screenHeight(): Int = instance?.resources?.displayMetrics?.heightPixels ?: 0

        /**
         * v2.1: verifica se existe um campo editável no ecrã actual.
         * Usado para aguardar o menu USSD aparecer (polling activo, sem delay cego).
         */
        fun temCampoInput(): Boolean {
            val service = instance ?: return false
            return service.checkCampoInput()
        }
    }

    // ============================================================
    // CICLO DE VIDA
    // ============================================================

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isServiceEnabled = true
        Log.i(TAG, "Serviço de acessibilidade ligado")

        serviceInfo = serviceInfo?.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            notificationTimeout = 15
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        lastEventPackage = event.packageName?.toString() ?: ""

        val root = rootInActiveWindow ?: return
        try {
            lastScreenPackage = root.packageName?.toString() ?: ""
            val fullText = extractAllText(root)
            if (fullText.isNotBlank() && fullText != lastScreenText) {
                lastScreenText = fullText
                lastScreenAt = System.currentTimeMillis()
                Log.d(TAG, "Ecrã ($lastScreenPackage):\n$fullText")
                textListeners.forEach { it.invoke(fullText) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "onAccessibilityEvent", e)
        } finally {
            root.recycle()
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Serviço interrompido")
    }

    // ============================================================
    // REMOTE SUPPORT — gestos
    // ============================================================
    fun performTap(px: Float, py: Float): Boolean {
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            val path = Path().apply { moveTo(px, py) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 50)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
            true
        } catch (e: Exception) {
            Log.w(TAG, "performTap: ${e.message}")
            false
        }
    }

    fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
            true
        } catch (e: Exception) {
            Log.w(TAG, "performSwipe: ${e.message}")
            false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        isServiceEnabled = false
        Log.i(TAG, "Serviço destruído")
    }

    // ============================================================
    // VERIFICAÇÃO DE CAMPO INPUT
    // ============================================================

    /**
     * v2.1: verifica (síncrono, na main thread) se existe um campo editável.
     * Não bloqueia mais de 500ms.
     */
    private fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                @Suppress("DEPRECATION")
                node.recycle()
            } catch (_: Exception) {}
        }
    }

    private fun checkCampoInputDireto(): Boolean {
        return try {
            val root = rootInActiveWindow ?: return false
            var input: AccessibilityNodeInfo? = null
            try {
                input = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditText(root)
                input != null
            } finally {
                if (input !== root) safeRecycle(input)
                safeRecycle(root)
            }
        } catch (e: Exception) {
            Log.w(TAG, "checkCampoInput: ${e.message}")
            false
        }
    }

    private fun checkCampoInput(): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return checkCampoInputDireto()
        }
        val latch = CountDownLatch(1)
        val result = AtomicBoolean(false)
        mainHandler.post {
            try {
                result.set(checkCampoInputDireto())
            } finally {
                latch.countDown()
            }
        }
        return try {
            latch.await(500, TimeUnit.MILLISECONDS) && result.get()
        } catch (_: InterruptedException) {
            false
        }
    }

    // ============================================================
    // APENAS COLAR — síncrono com confirmação (sem deadlock na MainThread)
    // ============================================================

    private fun performApenasColarDireto(value: String): Boolean {
        return try {
            val root = rootInActiveWindow
            if (root == null) {
                Log.w(TAG, "apenasColar: rootInActiveWindow null")
                return false
            }
            var input: AccessibilityNodeInfo? = null
            try {
                // 1) Encontrar campo editável
                input = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findEditText(root)
                if (input == null) {
                    Log.w(TAG, "apenasColar: sem campo de input")
                    return false
                }

                // 2) Focar
                input.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                input.performAction(AccessibilityNodeInfo.ACTION_CLICK)

                // 3) SET_TEXT (síncrono)
                val args = Bundle()
                args.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    value
                )
                val setOk = input.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT, args
                )

                if (!setOk) {
                    Log.w(TAG, "apenasColar: ACTION_SET_TEXT falhou")
                    return false
                }

                // 4) Refresh + leitura imediata (sem delay cego)
                input.refresh()
                val textoAtual = input.text?.toString() ?: ""

                if (textoAtual.contains(value)) {
                    Log.i(TAG, "apenasColar: ✓ '$value' confirmado")
                    true
                } else {
                    Log.w(TAG, "apenasColar: campo tem '$textoAtual' (esperado '$value')")
                    false
                }
            } finally {
                if (input !== root) safeRecycle(input)
                safeRecycle(root)
            }
        } catch (e: Exception) {
            Log.e(TAG, "performApenasColar", e)
            false
        }
    }

    private fun performApenasColar(value: String): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return performApenasColarDireto(value)
        }
        val latch = CountDownLatch(1)
        val result = AtomicBoolean(false)

        mainHandler.post {
            try {
                result.set(performApenasColarDireto(value))
            } finally {
                latch.countDown()
            }
        }

        return try {
            latch.await(2, TimeUnit.SECONDS) && result.get()
        } catch (_: InterruptedException) {
            false
        }
    }

    // ============================================================
    // HELPERS INTERNOS
    // ============================================================

    private fun extractAllText(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val sb = StringBuilder()
        collectText(node, sb)
        return sb.toString().trim()
    }

    private fun collectText(node: AccessibilityNodeInfo, sb: StringBuilder) {
        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (!text.isNullOrBlank()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(text)
        } else if (!desc.isNullOrBlank()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(desc)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collectText(child, sb)
            } finally {
                child.recycle()
            }
        }
    }

    private fun findEditText(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cls = node.className?.toString() ?: ""
        if (cls.contains("EditText", ignoreCase = true) ||
            cls.contains("AppCompatEditText", ignoreCase = true)
        ) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditText(child)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    private fun performClickByText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        var nodes: List<AccessibilityNodeInfo> = emptyList()
        try {
            nodes = root.findAccessibilityNodeInfosByText(text) ?: emptyList()
            for (node in nodes) {
                var clickable: AccessibilityNodeInfo? = node
                try {
                    while (clickable != null && !clickable.isClickable) {
                        val parent = clickable.parent
                        if (clickable !== node) safeRecycle(clickable)
                        clickable = parent
                    }
                    if (clickable != null && clickable.isClickable) {
                        val ok = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        if (ok) {
                            Log.i(TAG, "Cliquei \"$text\"")
                            return true
                        }
                    }
                } finally {
                    if (clickable !== node) safeRecycle(clickable)
                }
            }
            Log.w(TAG, "Botão \"$text\" não encontrado")
            return false
        } finally {
            for (n in nodes) {
                if (n !== root) safeRecycle(n)
            }
            safeRecycle(root)
        }
    }
}
