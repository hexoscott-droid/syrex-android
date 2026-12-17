package com.meganet.syrex.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.meganet.syrex.BuildConfig
import com.meganet.syrex.api.ApiClient
import com.meganet.syrex.settings.SyrexSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Atualização do app dentro da própria aplicação.
 *
 * Lê GET /api/app/versao no bot, mostra as novidades e instala a APK
 * depois de verificar o SHA-256. A APK é assinada com a mesma chave da
 * versão instalada (secrets do GitHub Actions).
 */
object AppUpdater {

    private const val PREFS = "syrex_update"
    private const val KEY_ULTIMA_VERIFICACAO = "ultima_verificacao"
    private const val KEY_PENDENTE = "pendente"
    private const val INTERVALO_MS = 24L * 60L * 60L * 1000L

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val changelog: List<String>,
        val minVersionCode: Int,
        val publicadoEm: String
    )

    /** Verifica ao abrir o app (no máximo uma vez a cada 24 h). */
    fun verificarAoAbrir(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val agora = System.currentTimeMillis()
        val ultima = prefs.getLong(KEY_ULTIMA_VERIFICACAO, 0L)
        if (agora - ultima < INTERVALO_MS) return
        prefs.edit().putLong(KEY_ULTIMA_VERIFICACAO, agora).apply()
        (activity as? LifecycleOwner)?.lifecycleScope?.launch {
            val info = verificarRemoto() ?: return@launch
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (info.versionCode > BuildConfig.VERSION_CODE) mostrarDialogo(activity, info)
        }
    }

    /** Verificação manual em Definições → Sobre. */
    fun verificarManual(activity: Activity) {
        Toast.makeText(activity, "A procurar atualização…", Toast.LENGTH_SHORT).show()
        (activity as? LifecycleOwner)?.lifecycleScope?.launch {
            val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit().putLong(KEY_ULTIMA_VERIFICACAO, System.currentTimeMillis()).apply()
            val info = verificarRemoto()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (info == null) {
                Toast.makeText(activity, "Não foi possível verificar atualizações", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (info.versionCode > BuildConfig.VERSION_CODE) {
                mostrarDialogo(activity, info)
            } else {
                Toast.makeText(
                    activity,
                    "Já tem a versão mais recente (${BuildConfig.VERSION_NAME})",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    /** Retoma a atualização depois de o utilizador autorizar "instalar apps desconhecidos". */
    fun retomarPendente(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PENDENTE, null) ?: return
        if (!activity.packageManager.canRequestPackageInstalls()) return
        prefs.edit().remove(KEY_PENDENTE).apply()
        val info = lerPendente(raw) ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        if (info.versionCode > BuildConfig.VERSION_CODE) baixarEInstalar(activity, info)
    }

    private suspend fun verificarRemoto(): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val resp = ApiClient.get(SyrexSettings.DOMINIO_OFICIAL).appVersao()
            if (!resp.isSuccessful) return@withContext null
            val json = resp.body()?.toString() ?: return@withContext null
            val body = JSONObject(json)
            if (!body.optBoolean("ok", false)) return@withContext null
            val versionCode = body.optInt("versionCode", 0)
            val versionName = body.optString("versionName", "").trim()
            val apkUrl = body.optString("apk_url", "").trim()
            val sha256 = body.optString("sha256", "").trim()
            if (versionCode <= 0 || apkUrl.isBlank() || sha256.isBlank()) return@withContext null
            val changelog = ArrayList<String>()
            body.optJSONArray("changelog")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val linha = arr.optString(i, "").trim()
                    if (linha.isNotEmpty()) changelog.add(linha)
                }
            }
            if (changelog.isEmpty()) {
                val texto = body.optString("changelog", "").trim()
                if (texto.isNotEmpty()) {
                    texto.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { changelog.add(it) }
                }
            }
            UpdateInfo(
                versionCode = versionCode,
                versionName = versionName.ifBlank { versionCode.toString() },
                apkUrl = apkUrl,
                sha256 = sha256,
                changelog = changelog,
                minVersionCode = body.optInt("minVersionCode", 0),
                publicadoEm = body.optString("publicado_em", "").trim()
            )
        } catch (_: Exception) {
            // 404, sem rede ou resposta inválida: tratar como "sem atualização".
            null
        }
    }

    private fun mostrarDialogo(activity: Activity, info: UpdateInfo) {
        if (activity.isFinishing || activity.isDestroyed) return
        val obrigatorio = info.minVersionCode > 0 && BuildConfig.VERSION_CODE < info.minVersionCode
        val mensagem = buildString {
            append("Versão ").append(info.versionName)
            append(" disponível (instalada: ").append(BuildConfig.VERSION_NAME).append(").")
            if (info.changelog.isNotEmpty()) {
                append("\n\nNovidades:\n")
                info.changelog.forEach { append("• ").append(it).append("\n") }
            }
            if (obrigatorio) {
                append("\nEsta atualização é obrigatória para continuar a usar o app.")
            }
        }.trim()

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("Atualização disponível")
            .setMessage(mensagem)
            .setPositiveButton("Atualizar", null)
        if (!obrigatorio) builder.setNegativeButton("Depois", null)

        val dialog = builder.create()
        dialog.setCancelable(!obrigatorio)
        dialog.setCanceledOnTouchOutside(!obrigatorio)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                dialog.dismiss()
                iniciarAtualizacao(activity, info)
            }
        }
        dialog.show()
    }

    private fun iniciarAtualizacao(activity: Activity, info: UpdateInfo) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            guardarPendente(activity, info)
            try {
                val i = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(i)
                Toast.makeText(
                    activity,
                    "Permita instalar apps desconhecidos para o Syrex e volte ao app.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Exception) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
                    Toast.makeText(
                        activity,
                        "Permita instalar apps desconhecidos para o Syrex e volte ao app.",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Exception) {
                    Toast.makeText(activity, "Não foi possível abrir as definições de instalação", Toast.LENGTH_LONG).show()
                }
            }
            return
        }
        baixarEInstalar(activity, info)
    }

    private fun baixarEInstalar(activity: Activity, info: UpdateInfo) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val tvProgresso = TextView(activity).apply {
            text = "A transferir atualização…"
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        val barra = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
            addView(tvProgresso)
            addView(barra)
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("A atualizar Syrex ${info.versionName}")
            .setView(layout)
            .setCancelable(false)
            .create()
        dialog.show()

        val handler = Handler(Looper.getMainLooper())
        (activity as? LifecycleOwner)?.lifecycleScope?.launch {
            val resultado = withContext(Dispatchers.IO) {
                try {
                    val ficheiro = descarregar(activity, info) { pct ->
                        handler.post {
                            barra.progress = pct
                            tvProgresso.text = "A transferir atualização… $pct%"
                        }
                    }
                    val hash = sha256(ficheiro)
                    if (hash.equals(info.sha256, ignoreCase = true)) {
                        Result.success<File>(ficheiro)
                    } else {
                        ficheiro.delete()
                        Result.failure<File>(IOException("Transferência inválida, tente novamente"))
                    }
                } catch (e: Exception) {
                    Result.failure<File>(e)
                }
            }
            handler.post {
                try { dialog.dismiss() } catch (_: Exception) {}
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            resultado.onSuccess { ficheiro ->
                instalar(activity, ficheiro)
            }.onFailure { e ->
                MaterialAlertDialogBuilder(activity)
                    .setTitle("Atualização falhou")
                    .setMessage(e.message ?: "Não foi possível transferir a atualização")
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    /** Descarrega para cacheDir/update.apk; retoma com Range se houver uma parte. */
    private fun descarregar(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val ficheiro = File(context.cacheDir, "update.apk")
        val parte = File(context.cacheDir, "update.apk.part")
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
        var ultimoErro: Exception? = null
        for (tentativa in 1..3) {
            try {
                val existente = if (parte.exists()) parte.length() else 0L
                val req = Request.Builder().url(info.apkUrl).get()
                if (existente > 0) req.header("Range", "bytes=$existente-")
                client.newCall(req.build()).execute().use { resp ->
                    if (resp.code == 416 && existente > 0) {
                        parte.delete()
                        throw IOException("Intervalo inválido; recomeçar")
                    }
                    if (!resp.isSuccessful) throw IOException("Falha HTTP ${resp.code}")
                    val append = existente > 0 && resp.code == 206
                    val corpo = resp.body ?: throw IOException("Resposta vazia")
                    val tamanho = corpo.contentLength()
                    val total = if (tamanho >= 0) tamanho + (if (append) existente else 0L) else -1L
                    var escritos = if (append) existente else 0L
                    FileOutputStream(parte, append).use { out ->
                        corpo.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                escritos += n
                                if (total > 0) {
                                    onProgress(((escritos * 100) / total).toInt().coerceIn(0, 100))
                                }
                            }
                        }
                    }
                    if (total > 0 && escritos < total) throw IOException("Transferência incompleta")
                    onProgress(100)
                    if (ficheiro.exists()) ficheiro.delete()
                    if (!parte.renameTo(ficheiro)) {
                        parte.copyTo(ficheiro, overwrite = true)
                        parte.delete()
                    }
                    return ficheiro
                }
            } catch (e: IOException) {
                ultimoErro = e
                if (tentativa >= 3) throw e
            }
        }
        throw ultimoErro ?: IOException("Falha na transferência")
    }

    private fun sha256(ficheiro: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        ficheiro.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun instalar(activity: Activity, ficheiro: File) {
        try {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                ficheiro
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("Não foi possível abrir o instalador")
                .setMessage(e.message ?: "Erro desconhecido")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun guardarPendente(context: Context, info: UpdateInfo) {
        try {
            val o = JSONObject()
            o.put("versionCode", info.versionCode)
            o.put("versionName", info.versionName)
            o.put("apkUrl", info.apkUrl)
            o.put("sha256", info.sha256)
            o.put("minVersionCode", info.minVersionCode)
            o.put("publicadoEm", info.publicadoEm)
            val arr = JSONArray()
            info.changelog.forEach { arr.put(it) }
            o.put("changelog", arr)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDENTE, o.toString())
                .apply()
        } catch (_: Exception) {
            // sem pendente: o utilizador pode voltar a tocar em "Atualizar"
        }
    }

    private fun lerPendente(raw: String): UpdateInfo? {
        return try {
            val o = JSONObject(raw)
            val changelog = ArrayList<String>()
            o.optJSONArray("changelog")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val linha = arr.optString(i, "").trim()
                    if (linha.isNotEmpty()) changelog.add(linha)
                }
            }
            val info = UpdateInfo(
                versionCode = o.optInt("versionCode", 0),
                versionName = o.optString("versionName", ""),
                apkUrl = o.optString("apkUrl", ""),
                sha256 = o.optString("sha256", ""),
                changelog = changelog,
                minVersionCode = o.optInt("minVersionCode", 0),
                publicadoEm = o.optString("publicadoEm", "")
            )
            if (info.versionCode <= 0 || info.apkUrl.isBlank() || info.sha256.isBlank()) null else info
        } catch (_: Exception) {
            null
        }
    }
}
