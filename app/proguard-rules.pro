# R8/ProGuard rules for Drishti Remote release builds.

# Keep annotations needed by kotlinx.serialization and runtime metadata consumers.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,AnnotationDefault,InnerClasses,Signature,Exceptions

# kotlinx.serialization: @Serializable models/enums are persisted in DataStore, updater staging
# preferences and the pending-release cache. Keep the generated serializers reachable.
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}

-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

# App/core enum constant names are persisted in JSON (ConnectionRoute, SessionOutcome) and parsed
# with valueOf() from saved state and notification extras.
-keepclassmembers enum dev.drishti.** {
    *;
}

# WorkManager instantiates workers reflectively from their persisted class names.
-keep class dev.drishti.remote.update.UpdateCheckWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class dev.drishti.remote.update.UpdateDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# OkHttp references optional TLS providers that are not bundled with the app.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
