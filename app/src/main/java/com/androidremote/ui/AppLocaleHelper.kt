package com.androidremote.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.StringRes
import com.androidremote.R
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.domain.model.AppAccentTheme
import com.androidremote.domain.model.AppAppearanceMode
import com.androidremote.domain.model.AppLanguage
import com.androidremote.domain.model.HapticDiagTestMode
import com.androidremote.domain.model.HapticEngine
import com.androidremote.domain.model.HapticIntensity
import com.androidremote.domain.model.HapticScope
import com.androidremote.domain.model.KeyboardHapticTriggerMode
import com.androidremote.domain.model.KeyboardSize
import com.androidremote.domain.model.SpecialKeysPosition
import com.androidremote.domain.model.ToolbarPosition
import java.util.Locale

/**
 * Resolución de idioma por aplicación basada en recursos estándar de Android (values / values-es / values-en)
 * y Context.createConfigurationContext(), permitiendo cambio instantáneo sin recrear la Activity ni cortar TCP.
 */
object AppLocaleHelper {

    private const val PREFS_NAME = "android_remote_connection_prefs"
    private const val KEY_APP_LANGUAGE = "app_language"

    fun resolveEffectiveLocale(language: AppLanguage, baseConfig: Configuration): Locale {
        return when (language) {
            AppLanguage.SPANISH -> Locale("es")
            AppLanguage.ENGLISH -> Locale("en")
            AppLanguage.AUTOMATIC -> {
                val systemLocale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !baseConfig.locales.isEmpty) {
                    baseConfig.locales[0]
                } else {
                    @Suppress("DEPRECATION")
                    baseConfig.locale ?: Locale.getDefault()
                }
                when (systemLocale.language.lowercase(Locale.ROOT)) {
                    "en" -> Locale("en")
                    "es" -> Locale("es")
                    // Respaldo definido por producto para idiomas del sistema no soportados
                    else -> Locale("es")
                }
            }
        }
    }

    fun readSavedLanguage(context: Context): AppLanguage {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AppLanguage.fromPrefValue(prefs.getString(KEY_APP_LANGUAGE, AppLanguage.DEFAULT.prefValue))
    }

    fun localizedContext(context: Context, language: AppLanguage? = null): Context {
        val effectiveLanguage = language ?: readSavedLanguage(context)
        val baseConfig = context.resources.configuration
        val locale = resolveEffectiveLocale(effectiveLanguage, baseConfig)
        val newConfig = Configuration(baseConfig).apply {
            setLocale(locale)
        }
        return context.createConfigurationContext(newConfig)
    }
}

@StringRes
fun AppLanguage.labelRes(): Int = when (this) {
    AppLanguage.AUTOMATIC -> R.string.lang_automatic
    AppLanguage.SPANISH -> R.string.lang_spanish
    AppLanguage.ENGLISH -> R.string.lang_english
}

@StringRes
fun AppAppearanceMode.labelRes(): Int = when (this) {
    AppAppearanceMode.DARK -> R.string.appearance_dark
    AppAppearanceMode.LIGHT -> R.string.appearance_light
    AppAppearanceMode.SOFT_GRAY -> R.string.appearance_soft_gray
    AppAppearanceMode.CREAM -> R.string.appearance_cream
    AppAppearanceMode.AUTOMATIC -> R.string.appearance_automatic
}

@StringRes
fun AppAccentTheme.labelRes(): Int = when (this) {
    AppAccentTheme.GREEN -> R.string.accent_green
    AppAccentTheme.BLUE -> R.string.accent_blue
    AppAccentTheme.PURPLE -> R.string.accent_purple
    AppAccentTheme.ORANGE -> R.string.accent_orange
}

@StringRes
fun SpecialKeysPosition.labelRes(): Int = when (this) {
    SpecialKeysPosition.TOP -> R.string.pos_top
    SpecialKeysPosition.BOTTOM -> R.string.pos_bottom
}

@StringRes
fun ToolbarPosition.labelRes(): Int = when (this) {
    ToolbarPosition.CENTER -> R.string.toolbar_pos_center
    ToolbarPosition.BOTTOM -> R.string.toolbar_pos_bottom
}

@StringRes
fun ToolbarPosition.descriptionRes(): Int = when (this) {
    ToolbarPosition.CENTER -> R.string.toolbar_pos_center_desc
    ToolbarPosition.BOTTOM -> R.string.toolbar_pos_bottom_desc
}

@StringRes
fun KeyboardSize.labelRes(): Int = when (this) {
    KeyboardSize.NORMAL -> R.string.kb_size_normal
    KeyboardSize.LARGE -> R.string.kb_size_large
    KeyboardSize.EXTRA_LARGE -> R.string.kb_size_extra_large
}

@StringRes
fun HapticIntensity.labelRes(): Int = when (this) {
    HapticIntensity.SOFT -> R.string.haptic_intensity_soft
    HapticIntensity.MEDIUM -> R.string.haptic_intensity_medium
    HapticIntensity.STRONG -> R.string.haptic_intensity_strong
}

@StringRes
fun HapticScope.labelRes(): Int = when (this) {
    HapticScope.KEYBOARD_ONLY -> R.string.haptic_scope_kb_only
    HapticScope.KEYBOARD_AND_MOUSE_BUTTONS -> R.string.haptic_scope_kb_and_mouse
}

@StringRes
fun HapticEngine.labelRes(): Int = when (this) {
    HapticEngine.VIBRATION_EFFECT -> R.string.haptic_engine_effect
    HapticEngine.NATIVE_HAPTIC_FEEDBACK -> R.string.haptic_engine_native
}

@StringRes
fun KeyboardHapticTriggerMode.labelRes(): Int = when (this) {
    KeyboardHapticTriggerMode.ON_PRESS -> R.string.haptic_trigger_press
    KeyboardHapticTriggerMode.ON_RELEASE -> R.string.haptic_trigger_release
}

@StringRes
fun KeyboardHapticTriggerMode.descriptionRes(): Int = when (this) {
    KeyboardHapticTriggerMode.ON_PRESS -> R.string.haptic_trigger_press_desc
    KeyboardHapticTriggerMode.ON_RELEASE -> R.string.haptic_trigger_release_desc
}

@StringRes
fun HapticDiagTestMode.labelRes(): Int = when (this) {
    HapticDiagTestMode.OFF -> R.string.diag_mode_off
    HapticDiagTestMode.TEST_OUTSIDE -> R.string.diag_mode_outside
    HapticDiagTestMode.TEST_INSIDE -> R.string.diag_mode_inside
    HapticDiagTestMode.DOWN_VS_UP -> R.string.diag_mode_down_up
}

@StringRes
fun ConnectionChannel.labelRes(): Int = when (this) {
    ConnectionChannel.WIFI -> R.string.channel_wifi
    ConnectionChannel.BLUETOOTH -> R.string.channel_bluetooth
    ConnectionChannel.USB_ROOT_HID -> R.string.channel_usb_root_hid
    ConnectionChannel.USB_WINDOWS_RECEIVER -> R.string.channel_usb_windows_receiver
    ConnectionChannel.USB_ESP32_HID -> R.string.channel_usb_esp32_hid
}
