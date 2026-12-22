# ═══════════════════════════════════════════════
# Syrex v2.0 — ProGuard rules
# ═══════════════════════════════════════════════

# Manter modelos (usados em org.json manual e Gson)
-keep class com.meganet.syrex.model.** { *; }
-keep class com.meganet.syrex.ussd.PerfilUssd { *; }
-keep class com.meganet.syrex.ussd.PerfilPasso { *; }
-keep class com.meganet.syrex.ussd.UssdPasso { *; }
-keep class com.meganet.syrex.ussd.TransferRequest { *; }
-keep class com.meganet.syrex.ussd.TransferResult { *; }
-keep class com.meganet.syrex.ussd.PassoResultado { *; }
-keep class com.meganet.syrex.products.PackageProduct { *; }

# Retrofit
-keep interface com.meganet.syrex.api.SyrexApi { *; }
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn org.conscrypt.**
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking interface retrofit2.Call

# R8 full mode apaga as assinaturas genéricas das classes que não são
# guardadas. O Retrofit lê Continuation<Response<JsonObject>> por reflexão
# nas funções suspend; sem a assinatura dá
# "Class cannot be cast to java.lang.reflect.ParameterizedType".
-keep class kotlin.coroutines.Continuation { *; }
-keep class kotlin.coroutines.CoroutineContext { *; }
-keep class retrofit2.KotlinExtensions { *; }
-keep class retrofit2.KotlinExtensions$* { *; }
-if interface * { @retrofit2.http.* public *** *(...); }
-keep,allowoptimization,allowshrinking,allowobfuscation class <3>

# Gson (usado pelos modelos do Retrofit)
-keep class com.google.gson.** { *; }
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# org.json (usado manualmente no código)
-keep class org.json.** { *; }

# GodCode — usa PBKDF2/HMAC, não pode ser ofuscado
-keep class com.meganet.syrex.util.GodCode { *; }

# SyrexSettings — acedida via SharedPreferences (nome das chaves)
-keepclassmembers class com.meganet.syrex.settings.SyrexSettings {
    <fields>;
}

# Coroutines
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# Kotlin metadata (para reflexão de data classes)
-keep class kotlin.Metadata { *; }
-keepclassmembers class **$WhenMappings {
    <fields>;
}

# ═══════════════════════════════════════════════════════════
# v3.4 — Classes novas (Split, Live, Timeline, Notif)
# Adicionadas em Fases 3-5. R8 pode ofuscar/remover sem aviso.
# ═══════════════════════════════════════════════════════════

# SplitPlanner (sealed class Plan + nested)
-keep class com.meganet.syrex.data.SplitPlanner { *; }
-keep class com.meganet.syrex.data.SplitPlanner$* { *; }

# SimCapabilities (usada em comparação de estado)
-keep class com.meganet.syrex.data.SimCapabilities { *; }

# LiveState (singleton observável)
-keep class com.meganet.syrex.util.LiveState { *; }

# TimelineEvent (parse JSONL)
-keep class com.meganet.syrex.util.TimelineEvent { *; }
-keep class com.meganet.syrex.util.TimelineEvent$Categoria { *; }

# ErrorTranslator (data classes + enum)
-keep class com.meganet.syrex.util.ErrorTranslator { *; }
-keep class com.meganet.syrex.util.ErrorTranslator$* { *; }

# RetryPolicy
-keep class com.meganet.syrex.data.RetryPolicy { *; }

# FalhaNotifier (usa Intent + NotificationCompat)
-keep class com.meganet.syrex.util.FalhaNotifier { *; }

# AlertaNotifier / BackupManager
-keep class com.meganet.syrex.util.AlertaNotifier { *; }
-keep class com.meganet.syrex.util.BackupManager { *; }

# SmsLimiteReceiver (BroadcastReceiver via Manifest)
-keep class com.meganet.syrex.sms.SmsLimiteReceiver { *; }

# SimCardReceiver (BroadcastReceiver via Manifest)
-keep class com.meganet.syrex.service.SimCardReceiver { *; }

# v3.20 — Inteligência (timeout adaptativo, canais, rede, falhas)
-keep class com.meganet.syrex.intelligence.** { *; }
-keep class com.meganet.syrex.intelligence.AdaptiveTimeoutEngine { *; }
-keep class com.meganet.syrex.intelligence.AdaptiveReceiverManager { *; }
-keep class com.meganet.syrex.intelligence.NetworkIntelligence { *; }
-keep class com.meganet.syrex.intelligence.FailurePreventionEngine { *; }

# WorkManager — Worker instanciado por reflexão
-keep class com.meganet.syrex.service.SyncWorker { *; }
-keep class com.meganet.syrex.service.SyrexWorkScheduler { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
-dontwarn androidx.work.**
