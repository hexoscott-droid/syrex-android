package com.meganet.syrex.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Base64
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.meganet.syrex.remote.RemoteSupportClient
import com.meganet.syrex.remote.RemoteSupportConsent
import com.meganet.syrex.remote.RemoteSupportHolder
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.ussd.SyrexAccessibilityService
import java.io.ByteArrayOutputStream

/**
 * Serviço de partilha de ecrã para suporte remoto.
 *
 * Mantém-se vivo (START_STICKY + foreground + WakeLock) para que o Dono possa
 * aceder ao telefone a qualquer momento, sem nova autorização.
 */
class RemoteSupportService : Service() {

    companion object {
        private const val TAG = "RemoteSupportService"
        private const val CHANNEL_ID = "remote_support"
        private const val NOTIF_ID = 9101
        private const val FPS = 3
        private const val JPEG_QUALITY = 45
        private const val SCALE = 0.5f
        private const val ACTION_STOP = "com.meganet.syrex.REMOTE_STOP"

        @Volatile var instance: RemoteSupportService? = null

        fun start(ctx: Context) {
            val i = Intent(ctx, RemoteSupportService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            val i = Intent(ctx, RemoteSupportService::class.java)
                .putExtra("resultCode", resultCode)
                .putExtra("resultData", data)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            RemoteSupportConsent.setAutoShare(ctx, false)
            RemoteSupportConsent.clear()
            ctx.stopService(Intent(ctx, RemoteSupportService::class.java))
        }

        fun authorizeOwner(minutes: Int = 30): Boolean = instance?.authorizeOwnerNow(minutes) ?: false
        fun revokeOwner(): Boolean = instance?.revokeOwnerNow() ?: false
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var client: RemoteSupportClient? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var running = false
    private var screenWidth = 0
    private var screenHeight = 0
    private var density = 0
    @Volatile private var loggedFrame = false

    private val captureThread = Thread {
        while (running) {
            try {
                if (client?.isConnected() == true) captureOne()
            } catch (t: Throwable) {
                Log.w(TAG, "captura: ${t.message}")
            }
            try { Thread.sleep((1000 / FPS).toLong()) } catch (_: InterruptedException) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        val settings = SyrexSettings(this)
        client = RemoteSupportClient(
            onCommand = { cmd, x, y, x1, y1, x2, y2 -> handleCommand(cmd, x, y, x1, y1, x2, y2) },
            onStatus = { s -> Log.i(TAG, "canal: $s") }
        )
        val tenant = settings.tenantId.ifBlank { settings.clienteId }
        val autoAuth = getSharedPreferences("syrex_remote_prefs", Context.MODE_PRIVATE)
            .getBoolean("owner_authorized", false)
        client?.setAutoAuthorize(autoAuth)
        client?.connect(settings.botUrl, settings.tokenEfetivo(), settings.deviceId, tenant)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Log.i(TAG, "terminar pedido pela notificacao")
            RemoteSupportConsent.setAutoShare(this, false)
            RemoteSupportConsent.clear()
            stopSelf()
            return START_NOT_STICKY
        }
        return try {
            iniciar(intent)
        } catch (t: Throwable) {
            Log.e(TAG, "onStartCommand falhou", t)
            stopSelf()
            START_NOT_STICKY
        }
    }

    private fun iniciar(intent: Intent?): Int {
        if (running) {
            Log.i(TAG, "já a partilhar; arranque repetido ignorado")
            return START_STICKY
        }
        val notif = buildNotification("Partilha de ecrã ativa")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        // 1) consentimento vindo no Intent  2) memória  3) pendente
        projection = RemoteSupportHolder.projection
        if (projection == null) {
            var code = intent?.getIntExtra("resultCode", Int.MIN_VALUE) ?: Int.MIN_VALUE
            var data = if (Build.VERSION.SDK_INT >= 33)
                intent?.getParcelableExtra("resultData", Intent::class.java)
            else @Suppress("DEPRECATION") intent?.getParcelableExtra<Intent>("resultData")

            if (code == Int.MIN_VALUE || data == null) {
                if (RemoteSupportConsent.temConsentimento()) {
                    code = RemoteSupportConsent.resultCode()
                    data = RemoteSupportConsent.resultData()
                    Log.i(TAG, "a usar consentimento em memoria")
                } else {
                    code = com.meganet.syrex.remote.RemoteSupportPending.code
                    data = com.meganet.syrex.remote.RemoteSupportPending.data
                    Log.i(TAG, "a usar resultado guardado em memória")
                }
            }

            if (code != Int.MIN_VALUE && data != null) {
                RemoteSupportConsent.set(code, data)
                try {
                    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projection = mgr.getMediaProjection(code, data)
                } catch (e: Exception) {
                    Log.w(TAG, "getMediaProjection: ${e.message}")
                }
            }
        }

        val proj = projection
        if (proj == null) {
            Log.w(TAG, "sem MediaProjection")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "sistema revogou a projecção")
                    if (RemoteSupportConsent.isAutoShare(this@RemoteSupportService)) {
                        tentarRearmar()
                    } else {
                        stopSelf()
                    }
                }
            }, null)
        } catch (e: Exception) { Log.w(TAG, "registerCallback: ${e.message}") }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        density = metrics.densityDpi
        val w = (screenWidth * SCALE).toInt().coerceAtLeast(320)
        val h = (screenHeight * SCALE).toInt().coerceAtLeast(240)
        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        Log.i(TAG, "imageReader ok ${w}x${h}")
        virtualDisplay = proj.createVirtualDisplay(
            "syrex-remote", w, h, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )
        Log.i(TAG, "virtualDisplay criado: ${virtualDisplay != null}")

        reterWakeLock()
        running = true
        if (!captureThread.isAlive) captureThread.start()
        RemoteSupportHolder.active = true
        RemoteSupportHolder.projection = proj
        // autorização do dono é persistente: reenvia-se sozinha ao ligar
        val autoAuth = getSharedPreferences("syrex_remote_prefs", Context.MODE_PRIVATE)
            .getBoolean("owner_authorized", false)
        if (autoAuth) client?.sendAuthorizeOwner(30)
        return START_STICKY
    }

    /** Tenta retomar a captura com o mesmo consentimento (Android < 14). */
    private fun tentarRearmar() {
        val consentData = RemoteSupportConsent.resultData()
        if (!RemoteSupportConsent.temConsentimento() || consentData == null) { stopSelf(); return }
        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = mgr.getMediaProjection(RemoteSupportConsent.resultCode(), consentData)
            Log.i(TAG, "projecção rearmada: ${projection != null}")
            running = false
            iniciar(null)
        } catch (e: Exception) {
            Log.w(TAG, "tentarRearmar: ${e.message}")
            stopSelf()
        }
    }

    private fun reterWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Syrex::RemoteSupport").apply {
                setReferenceCounted(false)
                acquire()
            }
            Log.i(TAG, "wakelock activo")
        } catch (e: Exception) { Log.w(TAG, "wakelock: ${e.message}") }
    }

    override fun onDestroy() {
        instance = null
        running = false
        try { captureThread.join(1000) } catch (_: Exception) {}
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        client?.disconnect()
        client = null
        RemoteSupportHolder.active = false
        RemoteSupportHolder.projection = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun authorizeOwnerNow(minutes: Int = 30): Boolean {
        getSharedPreferences("syrex_remote_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("owner_authorized", true).apply()
        val c = client ?: return false
        c.setAutoAuthorize(true)
        return c.sendAuthorizeOwner(minutes)
    }

    fun revokeOwnerNow(): Boolean {
        getSharedPreferences("syrex_remote_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("owner_authorized", false).apply()
        val c = client ?: return false
        c.setAutoAuthorize(false)
        c.sendRevokeOwner()
        return true
    }

    private fun captureOne() {
        val reader = imageReader ?: return
        val image = try { reader.acquireLatestImage() } catch (e: Exception) { null } ?: return
        var full: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            val plane = image.planes[0]
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val rowPadding = rowStride - pixelStride * image.width
            val paddedWidth = image.width + (if (pixelStride > 0) rowPadding / pixelStride else 0)
            full = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val usable = if (paddedWidth != image.width)
                Bitmap.createBitmap(full, 0, 0, image.width, image.height) else full
            val target = 640
            scaled = if (usable.width > target)
                Bitmap.createScaledBitmap(usable, target, (usable.height * target / usable.width.coerceAtLeast(1)), true)
            else usable
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            client?.sendFrame(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
            if (!loggedFrame) {
                loggedFrame = true
                Log.i(TAG, "primeiro frame enviado: ${out.size()} bytes")
            }
            if (scaled !== usable) scaled.recycle()
            if (usable !== full) usable.recycle()
        } catch (e: Exception) {
            Log.w(TAG, "captureOne: ${e.message}")
        } finally {
            try { image.close() } catch (_: Exception) {}
            try { scaled?.recycle() } catch (_: Exception) {}
            try { full?.recycle() } catch (_: Exception) {}
        }
    }

    private fun handleCommand(cmd: String, x: Float, y: Float, x1: Float, y1: Float, x2: Float, y2: Float) {
        Log.i(TAG, "comando recebido cmd=$cmd x=$x y=$y tela=${screenWidth}x${screenHeight}")
        when (cmd) {
            "tap" -> {
                val px = (x.coerceIn(0f, 1f) * screenWidth)
                val py = (y.coerceIn(0f, 1f) * screenHeight)
                val ok = SyrexAccessibilityService.dispatchTap(px, py)
                Log.i(TAG, "dispatchTap px=$px py=$py ok=$ok")
            }
            "swipe" -> {
                val a = (x1.coerceIn(0f, 1f) * screenWidth)
                val b = (y1.coerceIn(0f, 1f) * screenHeight)
                val c = (x2.coerceIn(0f, 1f) * screenWidth)
                val d = (y2.coerceIn(0f, 1f) * screenHeight)
                val ok = SyrexAccessibilityService.dispatchSwipe(a, b, c, d)
                Log.i(TAG, "dispatchSwipe ok=$ok")
            }
            "back" -> SyrexAccessibilityService.dispatchGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> SyrexAccessibilityService.dispatchGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Suporte Remoto", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val parar = PendingIntent.getService(
            this, 1,
            Intent(this, RemoteSupportService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Syrex — Suporte Remoto")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setOngoing(true)
            .addAction(0, "Terminar", parar)
            .build()
    }
}
