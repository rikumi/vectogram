package com.vectogram.client

import android.content.Context
import com.vectogram.core.matrix.DataStorePreferencesRepository
import com.vectogram.core.matrix.MatrixMediaInterceptor
import com.vectogram.core.matrix.RealMatrixClientRepository
import com.vectogram.core.model.MatrixClientRepository
import com.vectogram.core.model.PreferencesRepository
import com.vectogram.core.model.StickerRepository
import com.vectogram.core.stickers.DefaultStickerRepository
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val baseOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val preferencesRepository: PreferencesRepository =
        DataStorePreferencesRepository(appContext)

    val realMatrixRepository: RealMatrixClientRepository =
        RealMatrixClientRepository(
            context = appContext,
            preferencesRepository = preferencesRepository,
            okHttpClient = baseOkHttpClient,
        )

    val matrixRepository: MatrixClientRepository
        get() = realMatrixRepository

    val stickerRepository: StickerRepository =
        DefaultStickerRepository(
            context = appContext,
            matrixRepository = matrixRepository,
            preferencesRepository = preferencesRepository,
            okHttpClient = baseOkHttpClient,
        )

    /**
     * OkHttpClient for Coil image loading with:
     * - Per-host concurrency cap to prevent Matrix 429 rate-limit bursts in large groups
     * - Bearer auth injection, 429/503/504 backoff retries, thumbnail->download & v1->v3 fallback
     * - Matrix Rust SDK media fetch fallback when all direct HTTP endpoints fail
     */
    val mediaOkHttpClient: OkHttpClient = baseOkHttpClient.newBuilder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 6
            },
        )
        .addInterceptor(
            MatrixMediaInterceptor(
                accessTokenProvider = { realMatrixRepository.currentAccessToken() },
                sdkFallback = { mxcUrl, width, height ->
                    runBlocking {
                        realMatrixRepository.fetchMediaBytesViaSdk(
                            mxcUrl = mxcUrl,
                            width = width,
                            height = height,
                        )
                    }
                },
            ),
        )
        .build()
}
