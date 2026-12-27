-dontobfuscate
-keepattributes *Annotation*, InnerClasses, Signature

# Keep all app classes, enums, and serializers intact
-keep class com.studyalert.assistant.** { *; }

# Keep ViewModels and AndroidViewModels
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keep class * extends androidx.lifecycle.AndroidViewModel {
    <init>(android.app.Application);
}

# Kotlinx Serialization
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.studyalert.assistant.**$$serializer { *; }
-keepclassmembers class com.studyalert.assistant.** {
    *** Companion;
}
-keepclasseswithmembers class com.studyalert.assistant.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# WorkManager & Room
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.WorkerParameters
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.startup.Initializer { *; }

# OkHttp / Coroutines
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
