package org.matrix.rustsdk

import android.content.Context
import android.util.Log
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.initPlatform

/**
 * Initializes the Matrix Rust SDK Android native environment (including rustls-platform-verifier
 * and Rust-to-Logcat tracing + Android-attached Tokio worker threads) with the Android [Context].
 *
 * All initialization steps are strictly serialized via [@Synchronized] so concurrent callers
 * (e.g. Application.onCreate and background login/session restore coroutines) never proceed into
 * Rust TLS code before `Java_org_matrix_rustsdk_Android_init` and `initPlatform` have completed.
 */
object Android {
    private const val TAG = "VectogramRustSdk"

    @Volatile
    private var libraryLoaded = false

    @Volatile
    private var nativeInitialized = false

    @Volatile
    private var platformInitialized = false

    @JvmStatic
    external fun init(context: Context)

    @Synchronized
    fun ensureInitialized(context: Context) {
        val appContext = context.applicationContext ?: context

        if (!libraryLoaded) {
            System.loadLibrary("matrix_sdk_ffi")
            libraryLoaded = true
        }

        if (!nativeInitialized) {
            // Warm up CertificateVerifier on the app ClassLoader before JNI threads call into it.
            runCatching {
                Class.forName(
                    "org.rustls.platformverifier.CertificateVerifier",
                    true,
                    appContext.classLoader,
                )
            }.onFailure { e ->
                Log.w(TAG, "CertificateVerifier warm-up warning: ${e.message}")
            }

            // Must run before any Rust HTTP/TLS call and before `initPlatform`, so `JavaVM::singleton()`
            // and `rustls-platform-verifier`'s global context/classloader are initialized first.
            init(appContext)
            nativeInitialized = true
        }

        if (!platformInitialized) {
            runCatching {
                initPlatform(
                    config = TracingConfiguration(
                        logLevel = LogLevel.INFO,
                        traceLogPacks = emptyList(),
                        extraTargets = listOf(
                            "matrix_sdk_http=debug",
                            "reqwest=debug",
                            "rustls=debug",
                            "rustls_platform_verifier=debug",
                        ),
                        writeToStdoutOrSystem = true,
                        writeToFiles = null,
                        sentryConfig = null,
                    ),
                    useLightweightTokioRuntime = false,
                )
                platformInitialized = true
            }.onFailure { e ->
                val msg = e.message.orEmpty()
                if (msg.contains("already initialized", ignoreCase = true)) {
                    platformInitialized = true
                } else {
                    Log.w(TAG, "initPlatform warning: $msg", e)
                }
            }
        }
    }

    fun isInitialized(): Boolean = nativeInitialized
}
