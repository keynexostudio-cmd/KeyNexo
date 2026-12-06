package com.androidremote.domain.model

/**
 * Identificadores estables (independientes del idioma) de las pestañas de Ajustes (Etapa C5.2-C20).
 */
enum class SettingsTabId(val prefValue: String) {
    CONNECTION("CONNECTION"),
    MOUSE("MOUSE"),
    KEYBOARD("KEYBOARD"),
    APPEARANCE("APPEARANCE"),
    ABOUT("ABOUT");

    companion object {
        val DEFAULT: SettingsTabId = CONNECTION

        fun fromPrefValue(value: String?): SettingsTabId =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Idioma seleccionable para la interfaz de AndroidRemote (Etapa C5.2-C18).
 * - AUTOMATIC: sigue el idioma del sistema (si no es español ni inglés, usa español como respaldo).
 * - SPANISH: fuerza toda la interfaz a español.
 * - ENGLISH: fuerza toda la interfaz a inglés.
 */
enum class AppLanguage(val prefValue: String) {
    AUTOMATIC("AUTOMATIC"),
    SPANISH("SPANISH"),
    ENGLISH("ENGLISH");

    companion object {
        val DEFAULT: AppLanguage = AUTOMATIC

        fun fromPrefValue(value: String?): AppLanguage =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Modo de apariencia seleccionable para toda la interfaz.
 * Por defecto es [DARK] para preservar la apariencia oscura actual en instalaciones existentes.
 */
enum class AppAppearanceMode(
    val prefValue: String,
    val displayName: String
) {
    DARK("DARK", "Oscuro"),
    LIGHT("LIGHT", "Claro"),
    SOFT_GRAY("SOFT_GRAY", "Gris suave"),
    CREAM("CREAM", "Crema / Beige"),
    AUTOMATIC("AUTOMATIC", "Automático");

    companion object {
        val DEFAULT: AppAppearanceMode = DARK

        fun fromPrefValue(value: String?): AppAppearanceMode =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Tema de color de acento seleccionable sobre el fondo oscuro por defecto.
 * El valor por defecto para instalaciones nuevas es [GREEN].
 */
enum class AppAccentTheme(
    val prefValue: String,
    val displayName: String
) {
    GREEN("GREEN", "Verde"),
    BLUE("BLUE", "Azul"),
    PURPLE("PURPLE", "Morado"),
    ORANGE("ORANGE", "Naranja");

    companion object {
        val DEFAULT: AppAccentTheme = GREEN

        fun fromPrefValue(value: String?): AppAccentTheme =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Define la disposición principal para el botón Swap (intercambio completo
 * entre la zona del Trackpad/Mouse y la zona del Teclado para uso con una sola mano).
 */
enum class WorkspaceSwapOrder {
    TRACKPAD_TOP_KEYBOARD_BOTTOM,
    KEYBOARD_TOP_TRACKPAD_BOTTOM
}

/**
 * Método configurable para liberar un botón bloqueado (LEFT o RIGHT) durante un arrastre.
 * - [DOUBLE_TAP]: comportamiento probado de dos toques dentro del intervalo configurado (valor por defecto).
 * - [SINGLE_TAP]: ejecuta la secuencia de liberación en un solo toque.
 */
enum class DragReleaseMethod(val prefValue: String) {
    SINGLE_TAP("SINGLE_TAP"),
    DOUBLE_TAP("DOUBLE_TAP");

    companion object {
        fun fromPrefValue(value: String?): DragReleaseMethod =
            entries.firstOrNull { it.prefValue == value } ?: DOUBLE_TAP
    }
}

/**
 * Método configurable de activación del arrastre persistente desde el trackpad (Fase D.2.6.4):
 * - [DOUBLE_TAP_HOLD]: comportamiento original validado (doble toque + mantener con ventana de protección).
 * - [SINGLE_TOUCH_HOLD]: clic simple inmediato (0 ms de espera) y arrastre persistente manteniendo 1 dedo quieto.
 */
enum class PersistentDragActivationMode(val prefValue: String) {
    DOUBLE_TAP_HOLD("DOUBLE_TAP_HOLD"),
    SINGLE_TOUCH_HOLD("SINGLE_TOUCH_HOLD");

    companion object {
        fun fromPrefValue(value: String?): PersistentDragActivationMode =
            entries.firstOrNull { it.prefValue == value } ?: DOUBLE_TAP_HOLD
    }
}

/**
 * Posición vertical configurable de los botones Atrás y Adelante en la columna de scroll (Fase D.2.8.1):
 * - [TOP]: encima de la flecha Subir (comportamiento original por defecto).
 * - [BOTTOM]: debajo de la flecha Bajar.
 */
enum class NavigationButtonsPosition(val prefValue: String) {
    TOP("TOP"),
    BOTTOM("BOTTOM");

    companion object {
        val DEFAULT: NavigationButtonsPosition = TOP

        fun fromPrefValue(value: String?): NavigationButtonsPosition =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Configuración de movimiento del puntero con valores por defecto equilibrados
 * y rangos definidos para sensibilidad, aceleración, suavizado e inercia.
 */
data class PointerMovementConfig(
    val sensitivity: Float = DEFAULT_SENSITIVITY,
    val accelerationFactor: Float = DEFAULT_ACCELERATION,
    val smoothingFactor: Float = DEFAULT_SMOOTHING,
    val deadZonePx: Float = DEFAULT_DEAD_ZONE_PX,
    val buttonLockHoldDurationMs: Long = DEFAULT_BUTTON_LOCK_HOLD_DURATION_MS,
    val dragReleaseMethod: DragReleaseMethod = DEFAULT_DRAG_RELEASE_METHOD,
    val doubleTapReleaseIntervalMs: Long = DEFAULT_DOUBLE_TAP_RELEASE_INTERVAL_MS,
    val scrollSpeed: Float = DEFAULT_SCROLL_SPEED,
    val tapToClickEnabled: Boolean = DEFAULT_TAP_TO_CLICK_ENABLED,
    val trackpadTapReleasesButtonsEnabled: Boolean = DEFAULT_TRACKPAD_TAP_RELEASES_BUTTONS_ENABLED,
    val dragActivationMode: PersistentDragActivationMode = DEFAULT_DRAG_ACTIVATION_MODE,
    val doubleTapProtectionIntervalMs: Long = DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS,
    val singleTouchHoldActivationMs: Long = DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS,
    val navigationButtonsPosition: NavigationButtonsPosition = DEFAULT_NAVIGATION_BUTTONS_POSITION,
    val leftHandedMode: Boolean = DEFAULT_LEFT_HANDED_MODE,
    val inertia: PointerInertiaConfig = PointerInertiaConfig()
) {
    companion object {
        const val DEFAULT_SENSITIVITY = 0.85f
        val SENSITIVITY_RANGE = 0.20f..3.00f

        const val DEFAULT_ACCELERATION = 0.25f
        val ACCELERATION_RANGE = 0.00f..1.50f

        const val DEFAULT_SMOOTHING = 0.30f
        val SMOOTHING_RANGE = 0.00f..0.85f

        const val DEFAULT_DEAD_ZONE_PX = 0.12f

        const val DEFAULT_BUTTON_LOCK_HOLD_DURATION_MS = 1500L
        val BUTTON_LOCK_HOLD_DURATION_MS_RANGE = 500f..3000f

        val DEFAULT_DRAG_RELEASE_METHOD = DragReleaseMethod.DOUBLE_TAP

        const val DEFAULT_DOUBLE_TAP_RELEASE_INTERVAL_MS = 700L
        val DOUBLE_TAP_RELEASE_INTERVAL_MS_RANGE = 300f..1200f

        const val DEFAULT_SCROLL_SPEED = 0.50f
        // Etapa C5.2-C22: máximo extendido +50% (1.00f -> 1.50f), preservando mínimo 0.10f y defecto 0.50f
        val SCROLL_SPEED_RANGE = 0.10f..1.50f

        const val DEFAULT_TAP_TO_CLICK_ENABLED = true
        const val DEFAULT_TRACKPAD_TAP_RELEASES_BUTTONS_ENABLED = true

        // Fase D.2.6.4: Dos modos seleccionables de activación del arrastre persistente
        val DEFAULT_DRAG_ACTIVATION_MODE = PersistentDragActivationMode.SINGLE_TOUCH_HOLD
        val LEGACY_DRAG_ACTIVATION_MODE = PersistentDragActivationMode.DOUBLE_TAP_HOLD

        const val DEFAULT_DOUBLE_TAP_PROTECTION_INTERVAL_MS = 380L
        val DOUBLE_TAP_PROTECTION_INTERVAL_MS_RANGE = 150f..600f
        const val DOUBLE_TAP_PROTECTION_INTERVAL_STEP_MS = 10L

        const val DEFAULT_SINGLE_TOUCH_HOLD_ACTIVATION_MS = 380L
        val SINGLE_TOUCH_HOLD_ACTIVATION_MS_RANGE = 250f..1500f
        const val SINGLE_TOUCH_HOLD_ACTIVATION_STEP_MS = 10L

        val DEFAULT_NAVIGATION_BUTTONS_POSITION = NavigationButtonsPosition.TOP

        // Fase D.5.5.0: Modo zurdo desactivado por defecto (modo diestro)
        const val DEFAULT_LEFT_HANDED_MODE = false
    }
}

/**
 * Configuración de inercia / impulso del cursor para reducir el movimiento de la mano.
 * Funciona de forma independiente a la sensibilidad del puntero y puede desactivarse
 * por completo para movimientos de precisión.
 */
data class PointerInertiaConfig(
    val isEnabled: Boolean = DEFAULT_INERTIA_ENABLED,
    val impulseIntensity: Float = DEFAULT_IMPULSE_INTENSITY,
    val durationMs: Long = DEFAULT_DURATION_MS,
    val decelerationRate: Float = DEFAULT_DECELERATION_RATE
) {
    companion object {
        const val DEFAULT_INERTIA_ENABLED = false

        const val DEFAULT_IMPULSE_INTENSITY = 1.00f
        val IMPULSE_INTENSITY_RANGE = 0.20f..3.00f

        const val DEFAULT_DURATION_MS = 800L
        val DURATION_MS_RANGE = 150f..2500f

        const val DEFAULT_DECELERATION_RATE = 0.35f
        val DECELERATION_RANGE = 0.05f..0.95f
    }
}

/**
 * Estado de los botones del mouse, con soporte explícito para mantener presionado
 * el botón central (MMB) al orbitar en Blender y otros programas 3D.
 */
data class MouseHoldState(
    val isLeftButtonLocked: Boolean = false,
    val isMiddleButtonHeld: Boolean = false,
    val isRightButtonLocked: Boolean = false
)

/** Botones físicos del mouse que se envían al receptor Windows. */
enum class MouseButton(val code: String) {
    LEFT("L"),
    RIGHT("R"),
    MIDDLE("M")
}

/** Acción sobre un botón: pulsar, soltar o clic completo (pulsar y soltar). */
enum class MouseButtonAction(val code: String) {
    DOWN("D"),
    UP("U"),
    CLICK("C")
}

/**
 * Acciones rápidas de productividad integradas en la barra intermedia:
 * - COPY: Ctrl + C
 * - CUT: Ctrl + X
 * - PASTE: Ctrl + V
 * - SWITCH_WINDOW: Alt + Tab (toque corto)
 * - TASK_VIEW: Win + Tab (pulsación larga para Vista de tareas de Windows)
 */
enum class ProductivityAction(val code: String) {
    COPY("COPY"),
    CUT("CUT"),
    PASTE("PASTE"),
    SWITCH_WINDOW("SWITCH_WINDOW"),
    TASK_VIEW("TASK_VIEW")
}

/**
 * Modos del teclado remoto, alternados exclusivamente mediante el botón ABC/123.
 */
enum class KeyboardMode {
    ALPHANUMERIC,
    NUMERIC_NAV
}

/**
 * Posición configurable de la fila de teclas especiales (Ctrl, Alt, Win, Esc, Tab, Supr, Fn)
 * respecto a las teclas principales del teclado.
 */
enum class SpecialKeysPosition(
    val prefValue: String,
    val displayName: String
) {
    TOP("TOP", "Arriba"),
    BOTTOM("BOTTOM", "Abajo");

    companion object {
        val DEFAULT: SpecialKeysPosition = TOP

        fun fromPrefValue(value: String?): SpecialKeysPosition =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Posición configurable de la barra de herramientas principal (Ajustes, Copiar, Cortar, Pegar,
 * Cambiar ventana, SWAP y modo 123/ABC) (Etapa C5.2-C15).
 * - CENTER: posición intermedia actual entre el grupo de teclado y el grupo de mouse (por defecto).
 * - BOTTOM: debajo del bloque principal inferior (teclado o botones del mouse según SWAP).
 */
enum class ToolbarPosition(
    val prefValue: String,
    val displayName: String,
    val description: String
) {
    CENTER("CENTER", "Central", "Posición actual."),
    BOTTOM("BOTTOM", "Inferior", "Debajo del teclado o los botones del mouse.");

    companion object {
        val DEFAULT: ToolbarPosition = CENTER

        fun fromPrefValue(value: String?): ToolbarPosition =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Tamaño configurable del teclado para accesibilidad (Etapa C5.2-C16):
 * - NORMAL: tamaño actual exacto.
 * - LARGE: teclas ~13% más altas.
 * - EXTRA_LARGE: teclas ~24% más altas.
 */
enum class KeyboardSize(
    val prefValue: String,
    val specialKeyHeightDp: Int,
    val numberRowHeightDp: Int,
    val mainKeyHeightDp: Int,
    val fnKeyHeightDp: Int,
    val fontBoostSp: Float
) {
    NORMAL(
        prefValue = "NORMAL",
        specialKeyHeightDp = 34,
        numberRowHeightDp = 36,
        mainKeyHeightDp = 38,
        fnKeyHeightDp = 30,
        fontBoostSp = 0f
    ),
    LARGE(
        prefValue = "LARGE",
        specialKeyHeightDp = 38,
        numberRowHeightDp = 41,
        mainKeyHeightDp = 43,
        fnKeyHeightDp = 34,
        fontBoostSp = 1.5f
    ),
    EXTRA_LARGE(
        prefValue = "EXTRA_LARGE",
        specialKeyHeightDp = 41,
        numberRowHeightDp = 44,
        mainKeyHeightDp = 47,
        fnKeyHeightDp = 36,
        fontBoostSp = 2.5f
    );

    companion object {
        val DEFAULT: KeyboardSize = NORMAL

        fun fromPrefValue(value: String?): KeyboardSize =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Intensidad configurable de la vibración táctil (Etapa C5.2-C).
 */
enum class HapticIntensity(
    val prefValue: String,
    val displayName: String
) {
    SOFT("SOFT", "Suave"),
    MEDIUM("MEDIUM", "Media"),
    STRONG("STRONG", "Fuerte");

    companion object {
        val DEFAULT: HapticIntensity = SOFT

        fun fromPrefValue(value: String?): HapticIntensity =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Alcance configurable de la vibración táctil (Etapa C5.2-C).
 */
enum class HapticScope(
    val prefValue: String,
    val displayName: String
) {
    KEYBOARD_ONLY("KEYBOARD_ONLY", "Solo teclado"),
    KEYBOARD_AND_MOUSE_BUTTONS("KEYBOARD_AND_MOUSE_BUTTONS", "Teclado y botones del mouse");

    companion object {
        val DEFAULT: HapticScope = KEYBOARD_AND_MOUSE_BUTTONS

        fun fromPrefValue(value: String?): HapticScope =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Motor seleccionable de respuesta háptica para comparación A/B (Etapa C5.2-C4):
 * - VIBRATION_EFFECT: motor actual con VibrationEffect.createOneShot + USAGE_TOUCH (API 33+).
 * - NATIVE_HAPTIC_FEEDBACK: motor nativo View.performHapticFeedback (KEYBOARD_TAP / LONG_PRESS).
 */
enum class HapticEngine(
    val prefValue: String,
    val displayName: String
) {
    VIBRATION_EFFECT("VIBRATION_EFFECT", "Actual (VibrationEffect)"),
    NATIVE_HAPTIC_FEEDBACK("NATIVE_HAPTIC_FEEDBACK", "Nativo de Android (HapticFeedback)");

    companion object {
        val DEFAULT: HapticEngine = VIBRATION_EFFECT

        fun fromPrefValue(value: String?): HapticEngine =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Momento configurable de disparo háptico para el teclado (Etapa C5.2-C13):
 * - ON_PRESS: vibrar inmediatamente al tocar la tecla (ACTION_DOWN).
 * - ON_RELEASE: comportamiento original, vibrar al completar el clic al soltar (ACTION_UP).
 */
enum class KeyboardHapticTriggerMode(
    val prefValue: String,
    val displayName: String,
    val description: String
) {
    ON_PRESS("ON_PRESS", "Al presionar", "Vibrar al tocar la tecla"),
    ON_RELEASE("ON_RELEASE", "Al soltar", "Vibrar al levantar el dedo");

    companion object {
        val DEFAULT: KeyboardHapticTriggerMode = ON_RELEASE

        fun fromPrefValue(value: String?): KeyboardHapticTriggerMode =
            entries.firstOrNull { it.prefValue == value } ?: DEFAULT
    }
}

/**
 * Configuración persistente de respuesta háptica (vibración al pulsar).
 */
data class HapticFeedbackConfig(
    val enabled: Boolean = true,
    val intensity: HapticIntensity = HapticIntensity.DEFAULT,
    val scope: HapticScope = HapticScope.DEFAULT,
    val engine: HapticEngine = HapticEngine.DEFAULT,
    val triggerMode: KeyboardHapticTriggerMode = KeyboardHapticTriggerMode.DEFAULT
)

/**
 * Configuración persistente de repetición automática de Backspace al mantener pulsado (Etapa C5.2-C14).
 */
data class BackspaceRepeatConfig(
    val enabled: Boolean = DEFAULT_ENABLED,
    val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    val repeatIntervalMs: Long = DEFAULT_REPEAT_INTERVAL_MS
) {
    companion object {
        const val DEFAULT_ENABLED = true
        const val DEFAULT_INITIAL_DELAY_MS = 450L
        val INITIAL_DELAY_MS_RANGE = 250f..800f
        const val INITIAL_DELAY_STEP_MS = 50L

        const val DEFAULT_REPEAT_INTERVAL_MS = 90L
        val REPEAT_INTERVAL_MS_RANGE = 50f..250f
        const val REPEAT_INTERVAL_STEP_MS = 10L
    }
}

/**
 * Configuración persistente de teclas de función F1–F12 (Fase D.2.8).
 * Controla únicamente el acceso directo por toque sostenido en la fila numérica (1–0 -> F1–F10),
 * las etiquetas secundarias sobre los números y el permiso de bloqueo persistente de FN.
 */
data class FunctionKeysConfig(
    val longPressEnabled: Boolean = DEFAULT_LONG_PRESS_ENABLED,
    val activationDurationMs: Long = DEFAULT_ACTIVATION_DURATION_MS,
    val showSecondaryLabels: Boolean = DEFAULT_SHOW_SECONDARY_LABELS,
    val allowFnLock: Boolean = DEFAULT_ALLOW_FN_LOCK
) {
    companion object {
        const val DEFAULT_LONG_PRESS_ENABLED = true
        const val DEFAULT_ACTIVATION_DURATION_MS = 1000L
        const val ACTIVATION_DURATION_MIN_MS = 500L
        const val ACTIVATION_DURATION_MAX_MS = 2500L
        const val ACTIVATION_DURATION_STEP_MS = 50L
        val ACTIVATION_DURATION_MS_RANGE = 500f..2500f

        const val DEFAULT_SHOW_SECONDARY_LABELS = true
        const val DEFAULT_ALLOW_FN_LOCK = true
    }
}

/**
 * Modo temporal de aislamiento diagnóstico háptico (Etapas C5.2-C7 y C5.2-C12):
 * - TEST_OUTSIDE / TEST_INSIDE: compara pulsaciones fuera y dentro de AnimatedContent.
 * - DOWN_VS_UP: compara disparo háptico en ACTION_DOWN vs ACTION_UP dentro del teclado.
 */
enum class HapticDiagTestMode(val displayName: String) {
    OFF("Desactivado"),
    TEST_OUTSIDE("TEST OUTSIDE"),
    TEST_INSIDE("TEST INSIDE"),
    DOWN_VS_UP("DOWN vs UP")
}

/**
 * Máscara de bits para modificadores físicos enviados atómicamente en KEY|<keyCode>|<modMask>.
 */
object KeyboardModifierMask {
    const val NONE = 0
    const val CTRL = 1 shl 0
    const val ALT = 1 shl 1
    const val SHIFT = 1 shl 2
    const val WIN = 1 shl 3
}

/**
 * Posición configurable del botón de micrófono de dictado por voz (Fase D.5.3.5).
 * Por defecto: [BOTTOM_TOOLBAR] para alcance cómodo con una mano incluso con teclado expandido.
 */
enum class VoiceMicrophonePosition(val prefValue: String) {
    BOTTOM_TOOLBAR("BOTTOM_TOOLBAR"),
    TOP_STRIP("TOP_STRIP"),
    BOTH("BOTH");

    val showInBottomToolbar: Boolean
        get() = this == BOTTOM_TOOLBAR || this == BOTH

    val showInTopStrip: Boolean
        get() = this == TOP_STRIP || this == BOTH

    companion object {
        val DEFAULT: VoiceMicrophonePosition = BOTTOM_TOOLBAR

        fun fromPrefValue(raw: String?): VoiceMicrophonePosition =
            entries.firstOrNull { it.prefValue.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/**
 * Perfil persistente del último computador conectado con éxito (Etapa C5.2-C21, Fase A.2).
 * Preparado para añadir identidad autenticada y emparejamiento en la Fase C.
 * Nunca almacena contraseñas ni secretos de autenticación.
 */
data class SavedComputerProfile(
    val displayName: String,
    val ipAddress: String,
    val tcpPort: Int,
    val connectionType: String = DEFAULT_CONNECTION_TYPE,
    val receiverId: String = "",
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val DEFAULT_CONNECTION_TYPE = "WIFI"
    }
}

/**
 * Preferencias persistentes de recuerdo y conexión automática al abrir la app (Fase A.2).
 */
data class AutoConnectSettings(
    val rememberLastComputer: Boolean = DEFAULT_REMEMBER_LAST_COMPUTER,
    val autoConnectOnLaunch: Boolean = DEFAULT_AUTO_CONNECT_ON_LAUNCH
) {
    companion object {
        const val DEFAULT_REMEMBER_LAST_COMPUTER = true
        const val DEFAULT_AUTO_CONNECT_ON_LAUNCH = true
    }
}

/**
 * Estado acotado y legible para el usuario durante el flujo de conexión automática al inicio.
 */
sealed interface AutoConnectStatus {
    data object Idle : AutoConnectStatus
    data object ConnectingLast : AutoConnectStatus
    data object Reconnecting : AutoConnectStatus
    data object WaitingForComputer : AutoConnectStatus
    data object WaitingForWifi : AutoConnectStatus
    data object ManuallyDisconnected : AutoConnectStatus
    data object SearchingSaved : AutoConnectStatus
    data object Unavailable : AutoConnectStatus
    data object ServerBusy : AutoConnectStatus
    data object PairingRequired : AutoConnectStatus
    data object IdentityMismatch : AutoConnectStatus
    data class ConnectedTo(val computerName: String) : AutoConnectStatus
}
