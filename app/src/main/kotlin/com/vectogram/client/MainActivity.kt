package com.vectogram.client

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vectogram.core.model.AppLanguage
import com.vectogram.core.model.AppThemeMode

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as VectogramApplication).container

        setContent {
            val prefs by container.preferencesRepository.preferences.collectAsStateWithLifecycle()

            LaunchedEffect(prefs.themeMode) {
                val isDark = prefs.themeMode != AppThemeMode.WHITE
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
            }

            VectogramApp(
                container = container,
                onApplyLanguage = ::applyAppLanguage,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        (application as? VectogramApplication)?.container?.matrixRepository?.ensureSyncRunning()
    }

    private fun applyAppLanguage(language: AppLanguage) {
        val locales = if (language == AppLanguage.SYSTEM || language.languageTag.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language.languageTag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }
}
