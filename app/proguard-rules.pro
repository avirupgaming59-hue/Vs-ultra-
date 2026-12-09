# Keep line numbers & source file for stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve @Keep annotations and annotated classes/members (including Firestore POJOs)
-keepattributes *Annotation*
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# Firestore data models (com.vsultra.app.domain)
-keep class com.vsultra.app.domain.UserAccountDoc { *; }
-keep class com.vsultra.app.domain.CloudWorkspaceDoc { *; }
-keep class com.vsultra.app.domain.CloudSpringCheckpointDoc { *; }
-keep class com.vsultra.app.domain.CloudBackupManifestDoc { *; }
-keepclassmembers class * {
    @com.google.firebase.firestore.DocumentId *;
    @com.google.firebase.firestore.ServerTimestamp *;
    @com.google.firebase.firestore.PropertyName *;
}

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.vsultra.app.**$$serializer { *; }
-keepclassmembers class com.vsultra.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.vsultra.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# WebView JavaScript Bridge (VsUltraWebBridge)
-keepattributes JavascriptInterface
-keep class com.vsultra.app.core.webview.VsUltraWebBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
