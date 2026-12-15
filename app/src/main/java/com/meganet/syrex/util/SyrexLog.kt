package com.meganet.syrex.util

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Diário interno do Syrex (memória + ficheiro opcional).
 * Thread-safe, escrita em disco assíncrona e rotação automática a 1 MB.
 */
object SyrexLog {

    private const val TAG = "SyrexLog"
    private const val MAX_LINHAS = 400
    private const val FILE_NAME = "syrex_audit.log"
    private const val MAX_FILE_BYTES = 1_048_576L   // 1 MB máximo em disco
    private const val KEEP_FILE_BYTES = 409_600     // mantém últimos ~400 KB ao rodar

    private val lock = Any()
    private val linhas = ArrayDeque<String>(MAX_LINHAS + 1)
    private val fmtThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    }
    private val diskExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SyrexLogWriter").apply { isDaemon = true }
    }

    @Volatile
    private var logDir: File? = null

    fun init(context: Context) {
        logDir = context.applicationContext.filesDir
    }

    fun i(tag: String, msg: String) = append("I", tag, msg)
    fun w(tag: String, msg: String) = append("W", tag, msg)
    fun e(tag: String, msg: String) = append("E", tag, msg)

    fun textoRecente(max: Int = 80): String {
        val snapshot = synchronized(lock) {
            if (linhas.isEmpty()) return "(sem eventos)"
            val n = linhas.size.coerceAtMost(max)
            linhas.toList().takeLast(n)
        }
        return snapshot.joinToString("\n")
    }

    fun limpar() {
        synchronized(lock) { linhas.clear() }
        diskExecutor.execute {
            try {
                file()?.writeText("")
            } catch (e: Exception) {
                Log.w("SyrexLog", "clear: ${e.message}")
            }
        }
    }

    fun ficheiro(): File? = file()

    private fun append(level: String, tag: String, msg: String) {
        val hora = fmtThreadLocal.get()!!.format(Date())
        val line = "$hora $level/$tag $msg"
        synchronized(lock) {
            linhas.addLast(line)
            while (linhas.size > MAX_LINHAS) {
                linhas.removeFirst()
            }
        }
        when (level) {
            "W" -> Log.w(TAG, "$tag $msg")
            "E" -> Log.e(TAG, "$tag $msg")
            else -> Log.i(TAG, "$tag $msg")
        }
        val f = file() ?: return
        diskExecutor.execute {
            try {
                rodarSeNecessario(f)
                f.appendText(line + "\n")
            } catch (e: Exception) {
                Log.w("SyrexLog", "append: ${e.message}")
            }
        }
    }

    private fun rodarSeNecessario(f: File) {
        if (!f.exists() || f.length() <= MAX_FILE_BYTES) return
        val bytes = f.readBytes()
        val inicio = (bytes.size - KEEP_FILE_BYTES).coerceAtLeast(0)
        // Alinha no próximo '\n' para não partir a primeira linha a meio
        var corte = inicio
        while (corte < bytes.size && bytes[corte] != '\n'.code.toByte()) {
            corte++
        }
        if (corte < bytes.size) corte++ else corte = inicio
        f.writeBytes(bytes.copyOfRange(corte, bytes.size))
    }

    private fun file(): File? {
        val dir = logDir ?: return null
        return File(dir, FILE_NAME)
    }
}
