package com.androidremote.domain.legal

import android.content.res.AssetManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

/**
 * Estado inmutable de aceptación local del Acuerdo de Licencia de Usuario Final (EULA)
 * de KeyNexo+ (Fase D.5.4.1).
 *
 * Política de versionado:
 * - Las actualizaciones ordinarias que mantengan [currentTermsVersion] preservan la aceptación.
 * - Solo una revisión sustancial de los términos que incremente [currentTermsVersion] volverá
 *   a solicitar aceptación expresa.
 * - El estado se persiste únicamente en almacenamiento local sin conexión y sin datos personales.
 */
data class EulaAcceptanceState(
    val acceptedVersion: Int,
    val currentTermsVersion: Int = EulaAcceptanceManager.CURRENT_EULA_VERSION
) {
    val isAcceptedForCurrentTerms: Boolean
        get() = acceptedVersion >= currentTermsVersion && currentTermsVersion > 0

    val requiresAcceptance: Boolean
        get() = !isAcceptedForCurrentTerms

    val isRemoteControlAllowed: Boolean
        get() = isAcceptedForCurrentTerms
}

/**
 * Coordinador puro y determinista del ciclo de aceptación del EULA (testeable en JVM).
 */
class EulaAcceptanceManager(
    initialAcceptedVersion: Int = 0,
    private val currentTermsVersion: Int = CURRENT_EULA_VERSION,
    private val persistAcceptedVersion: (Int) -> Unit = {}
) {
    private var state: EulaAcceptanceState = EulaAcceptanceState(
        acceptedVersion = initialAcceptedVersion.coerceAtLeast(0),
        currentTermsVersion = currentTermsVersion
    )

    val currentState: EulaAcceptanceState
        get() = state

    fun acceptCurrentTerms(): EulaAcceptanceState {
        state = EulaAcceptanceState(
            acceptedVersion = currentTermsVersion,
            currentTermsVersion = currentTermsVersion
        )
        persistAcceptedVersion(currentTermsVersion)
        return state
    }

    /**
     * Rechazar nunca guarda aceptación ni habilita el control remoto.
     */
    fun declineCurrentTerms(): EulaAcceptanceState {
        return state
    }

    companion object {
        const val CURRENT_EULA_VERSION: Int = 1
        const val ASSET_EULA_ES: String = "legal/eula_es.txt"
        const val ASSET_EULA_EN: String = "legal/eula_en.txt"

        fun resolveAssetPath(locale: Locale = Locale.getDefault()): String {
            val lang = locale.language.lowercase(Locale.ROOT)
            return if (lang == "en") ASSET_EULA_EN else ASSET_EULA_ES
        }

        fun loadEulaTextFromAssets(
            assets: AssetManager,
            locale: Locale = Locale.getDefault()
        ): String {
            val primary = resolveAssetPath(locale)
            val fallback = if (primary == ASSET_EULA_ES) ASSET_EULA_EN else ASSET_EULA_ES
            for (path in listOf(primary, fallback)) {
                try {
                    return assets.open(path).use { stream ->
                        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).readText()
                    }
                } catch (_: Exception) {
                }
            }
            return "KeyNexo+ End User License Agreement (Savage Studio — Fredy Soto). Contact: keynexostudio@gmail.com"
        }
    }
}
