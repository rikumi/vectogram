# R8 optimization & aggressive Miuix / unused Matrix SDK pruning
-optimizationpasses 5
-allowaccessmodification

# Keep Kotlinx Serialization generated serializers
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.vectogram.**$$serializer { *; }
-keepclassmembers class com.vectogram.** {
    *** Companion;
}
-keepclasseswithmembers class com.vectogram.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Precise JNA / UniFFI keep rules (allows R8 to prune unused Matrix SDK wrapper classes)
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * extends com.sun.jna.Structure$ByValue { *; }
-keep class * extends com.sun.jna.Structure$ByReference { *; }
-keep class * extends com.sun.jna.PointerType { *; }

# Direct JNI bridges called from libmatrix_sdk_ffi.so
-keep,includedescriptorclasses class org.matrix.rustsdk.** { *; }
-keep,includedescriptorclasses class org.rustls.platformverifier.** { *; }
-keepclassmembers class org.rustls.platformverifier.** { *; }
-keep class org.matrix.rustcomponents.sdk.SessionVerificationControllerDelegate { *; }
-keep class * implements org.matrix.rustcomponents.sdk.SessionVerificationControllerDelegate { *; }

-dontwarn com.sun.jna.**
-dontwarn java.awt.**
-dontwarn javax.naming.**
-dontwarn org.slf4j.**

# Strip verbose debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
    public static int i(...);
}
