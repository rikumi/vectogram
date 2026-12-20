# Precise JNA / UniFFI keep rules & Android rustls-platform-verifier JNI bridge
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-keep class * implements com.sun.jna.Callback { *; }
-keep class * extends com.sun.jna.Structure { *; }
-keep class * extends com.sun.jna.Structure$ByValue { *; }
-keep class * extends com.sun.jna.Structure$ByReference { *; }
-keep class * extends com.sun.jna.PointerType { *; }
-keep,includedescriptorclasses class org.matrix.rustsdk.** { *; }
-keep,includedescriptorclasses class org.rustls.platformverifier.** { *; }
