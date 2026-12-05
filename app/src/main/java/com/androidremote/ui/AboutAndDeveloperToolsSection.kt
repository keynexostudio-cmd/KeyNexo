package com.androidremote.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import com.androidremote.R
import com.androidremote.domain.legal.EulaAcceptanceManager
import com.androidremote.domain.model.AutoConnectStatus
import com.androidremote.domain.model.SettingsTabId
import com.androidremote.data.transport.ConnectionChannel
import com.androidremote.data.transport.ConnectionState
import com.androidremote.ui.theme.AndroidRemoteThemeTokens

/**
 * Constantes oficiales de identidad visual y marca para KeyNexo+ (Fases D.5.3.6 / D.5.3.7).
 * El applicationId y los paquetes Kotlin internos permanecen sin cambios.
 */
object KeyNexoBranding {
    const val APP_NAME = "KeyNexo+"
    const val STUDIO_NAME = "Savage Studio"
    const val CREATOR_NAME = "Fredy Soto"
    const val TAGLINE_ES = "Tu computador, a tu alcance."
    const val DEFAULT_VERSION_FALLBACK = "0.1.0"
    const val OFFICIAL_SUPPORT_EMAIL = "keynexostudio@gmail.com"
    /** Correo confirmado de la cuenta PayPal; nunca se construye una URL de pago automáticamente a partir de él. */
    const val PAYPAL_ACCOUNT_EMAIL = "keynexostudio@gmail.com"
    /** Sin enlace público de donación hasta que el usuario provea y apruebe una URL verificada. */
    val OFFICIAL_SUPPORT_URL: String? = null
}

/**
 * Constructor puro de URI mailto: respetuoso con la privacidad (Fase D.5.3.7).
 * Solo incluye destinatario y asunto; nunca adjunta archivos, registros ni datos del dispositivo.
 */
object SupportEmailIntentBuilder {
    fun buildMailtoUriString(
        recipient: String = KeyNexoBranding.OFFICIAL_SUPPORT_EMAIL,
        subject: String = "KeyNexo+ — Reporte o sugerencia"
    ): String {
        val encodedSubject = URLEncoder.encode(subject, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        return "mailto:$recipient?subject=$encodedSubject"
    }

    fun createSendToIntent(
        recipient: String = KeyNexoBranding.OFFICIAL_SUPPORT_EMAIL,
        subject: String = "KeyNexo+ — Reporte o sugerencia"
    ): Intent = Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.parse(buildMailtoUriString(recipient, subject))
    }
}

/**
 * Resultado inmutable de un toque sobre la versión en Acerca de para activar Herramientas de desarrollo.
 */
data class DeveloperUnlockTapResult(
    val tapCount: Int,
    val remainingTaps: Int,
    val justUnlocked: Boolean,
    val isEnabled: Boolean
)

/**
 * Rastreador puro y determinista de 7 toques para activar Herramientas de desarrollo.
 */
class DeveloperModeUnlockTracker(
    val requiredTaps: Int = DEFAULT_REQUIRED_TAPS
) {
    private var taps: Int = 0

    fun registerTap(currentlyEnabled: Boolean): DeveloperUnlockTapResult {
        if (currentlyEnabled) {
            taps = requiredTaps
            return DeveloperUnlockTapResult(
                tapCount = requiredTaps,
                remainingTaps = 0,
                justUnlocked = false,
                isEnabled = true
            )
        }
        taps = (taps + 1).coerceAtMost(requiredTaps)
        val remaining = (requiredTaps - taps).coerceAtLeast(0)
        val unlockedNow = remaining == 0
        return DeveloperUnlockTapResult(
            tapCount = taps,
            remainingTaps = remaining,
            justUnlocked = unlockedNow,
            isEnabled = unlockedNow
        )
    }

    fun reset() {
        taps = 0
    }

    companion object {
        const val DEFAULT_REQUIRED_TAPS = 7
    }
}

/**
 * Filtro puro para separar el estado en vivo de Wi-Fi del estado de otros transportes
 * (por ejemplo ESP32-S3 USB HID o Bluetooth) y de los datos históricos guardados.
 */
object WifiLiveStatusFilter {

    fun isWifiActive(activeChannel: ConnectionChannel): Boolean =
        activeChannel == ConnectionChannel.WIFI

    fun resolveLiveWifiState(
        activeChannel: ConnectionChannel,
        connectionState: ConnectionState
    ): ConnectionState = if (activeChannel == ConnectionChannel.WIFI) {
        connectionState
    } else {
        ConnectionState.Disconnected
    }

    fun resolveLiveWifiAutoConnectStatus(
        activeChannel: ConnectionChannel,
        autoConnectStatus: AutoConnectStatus
    ): AutoConnectStatus = if (activeChannel == ConnectionChannel.WIFI) {
        autoConnectStatus
    } else {
        AutoConnectStatus.Idle
    }

    fun isWifiLiveConnected(
        activeChannel: ConnectionChannel,
        connectionState: ConnectionState
    ): Boolean = activeChannel == ConnectionChannel.WIFI && connectionState is ConnectionState.Connected

    fun isWifiBusyOrRetrying(
        activeChannel: ConnectionChannel,
        connectionState: ConnectionState,
        autoConnectStatus: AutoConnectStatus
    ): Boolean {
        if (activeChannel != ConnectionChannel.WIFI) return false
        return connectionState is ConnectionState.Connecting ||
            (connectionState as? ConnectionState.Error)?.isRetrying == true ||
            autoConnectStatus is AutoConnectStatus.SearchingSaved ||
            autoConnectStatus is AutoConnectStatus.Reconnecting ||
            autoConnectStatus is AutoConnectStatus.WaitingForComputer ||
            autoConnectStatus is AutoConnectStatus.WaitingForWifi
    }
}

private fun resolveInstalledVersionName(context: Context): String {
    return try {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        info.versionName?.takeIf { it.isNotBlank() } ?: KeyNexoBranding.DEFAULT_VERSION_FALLBACK
    } catch (_: Exception) {
        KeyNexoBranding.DEFAULT_VERSION_FALLBACK
    }
}

@Composable
fun AboutAndDeveloperToolsSection(
    viewModel: ConnectionViewModel,
    pingSection: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    val developerToolsEnabled by viewModel.developerToolsEnabled.collectAsState()
    var showDeveloperTools by remember { mutableStateOf(false) }

    // Si el usuario desactiva Herramientas de desarrollo, cerrar la subpantalla inmediatamente.
    if (!developerToolsEnabled && showDeveloperTools) {
        showDeveloperTools = false
    }

    BackHandler(enabled = showDeveloperTools) {
        viewModel.stopConstantSpeedMotionTest()
        showDeveloperTools = false
    }

    if (showDeveloperTools && developerToolsEnabled) {
        DeveloperToolsSubScreen(
            viewModel = viewModel,
            pingSection = pingSection,
            onBack = {
                viewModel.stopConstantSpeedMotionTest()
                showDeveloperTools = false
            },
            onDisableDeveloperTools = {
                showDeveloperTools = false
                viewModel.updateDeveloperToolsEnabled(false)
            },
            modifier = modifier
        )
    } else {
        AboutSettingsScreen(
            viewModel = viewModel,
            developerToolsEnabled = developerToolsEnabled,
            onOpenDeveloperTools = { showDeveloperTools = true },
            onDisableDeveloperTools = { viewModel.updateDeveloperToolsEnabled(false) },
            modifier = modifier
        )
    }
}

@Composable
private fun AboutSettingsScreen(
    viewModel: ConnectionViewModel,
    developerToolsEnabled: Boolean,
    onOpenDeveloperTools: () -> Unit,
    onDisableDeveloperTools: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val versionName = remember(context) { resolveInstalledVersionName(context) }
    val scrollState = rememberPersistentSettingsScrollState(SettingsTabId.ABOUT, viewModel)
    val unlockTracker = remember { DeveloperModeUnlockTracker() }
    var remainingTapsHint by remember { mutableIntStateOf(0) }
    var justUnlockedBanner by remember { mutableStateOf(false) }
    var noEmailAppFound by remember { mutableStateOf(false) }
    var emailCopiedFeedback by remember { mutableStateOf(false) }
    var showEulaDialog by remember { mutableStateOf(false) }
    val supportSubject = stringResource(R.string.about_support_subject)
    val supportChooserTitle = stringResource(R.string.about_support_chooser_title)
    val activeLocale = LocalConfiguration.current.locales.get(0) ?: Locale.getDefault()
    val eulaFullText = remember(context, activeLocale) {
        EulaAcceptanceManager.loadEulaTextFromAssets(context.assets, activeLocale)
    }

    if (showEulaDialog) {
        AlertDialog(
            onDismissRequest = { showEulaDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.eula_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = eulaFullText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showEulaDialog = false }) {
                    Text(stringResource(R.string.about_legal_close_btn))
                }
            }
        )
    }

    Column(
        modifier = modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Tarjeta principal de marca: Arte institucional Savage Studio + KeyNexo+ / Fredy Soto
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Arte institucional oficial de Savage Studio (Imagen 2) manteniendo relación 1:1 sin distorsión
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.savage_studio_presentation),
                        contentDescription = stringResource(R.string.about_artwork_cd),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .widthIn(max = 210.dp)
                            .fillMaxWidth(0.62f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(22.dp))
                    )
                }

                Text(
                    text = KeyNexoBranding.APP_NAME,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.about_tagline),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.about_brand_studio),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.about_creator_line),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
                )

                // Versión tocable 7 veces para activar Herramientas de desarrollo
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val result = unlockTracker.registerTap(developerToolsEnabled)
                            remainingTapsHint = result.remainingTaps
                            if (result.justUnlocked) {
                                justUnlockedBanner = true
                                viewModel.updateDeveloperToolsEnabled(true)
                            }
                        }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.about_version_label, versionName),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!developerToolsEnabled && remainingTapsHint in 1..4) {
                            Text(
                                text = stringResource(R.string.about_dev_taps_remaining, remainingTapsHint),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else if (justUnlockedBanner && developerToolsEnabled) {
                            Text(
                                text = stringResource(R.string.about_dev_unlocked),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        // 2. Historia, propósito accesible y compromiso gratuito permanente
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_story_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.about_story_body),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 3. Reportar errores o enviar sugerencias (correo oficial sin adjuntos automáticos)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_support_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.about_support_body),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = {
                        emailCopiedFeedback = false
                        val emailIntent = SupportEmailIntentBuilder.createSendToIntent(
                            recipient = KeyNexoBranding.OFFICIAL_SUPPORT_EMAIL,
                            subject = supportSubject
                        )
                        try {
                            val chooser = Intent.createChooser(emailIntent, supportChooserTitle)
                            context.startActivity(chooser)
                            noEmailAppFound = false
                        } catch (_: ActivityNotFoundException) {
                            noEmailAppFound = true
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_support_email_btn),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (noEmailAppFound) {
                    Text(
                        text = stringResource(R.string.about_support_no_email_app),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(
                                KeyNexoBranding.APP_NAME,
                                KeyNexoBranding.OFFICIAL_SUPPORT_EMAIL
                            )
                        )
                        emailCopiedFeedback = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (emailCopiedFeedback) R.string.about_support_copied else R.string.about_support_copy_btn
                        ),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 4. Apoyo voluntario ("Invítame a un café") — sin URL inventada ni muro de pago
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_coffee_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.about_coffee_body),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {},
                    enabled = KeyNexoBranding.OFFICIAL_SUPPORT_URL != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_coffee_btn_pending),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 4b. Legal y Acuerdo de Licencia (EULA) offline accesible en cualquier momento
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.about_legal_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.about_legal_body),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { showEulaDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_legal_open_btn),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // 4. Acceso a Herramientas de desarrollo (oculto por defecto; visible solo al desbloquear)
        if (developerToolsEnabled) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.dev_tools_title),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.dev_tools_subtitle),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onOpenDeveloperTools,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.about_dev_open_btn),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            unlockTracker.reset()
                            remainingTapsHint = 0
                            justUnlockedBanner = false
                            onDisableDeveloperTools()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = AndroidRemoteThemeTokens.colors.statusError
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.about_dev_disable_btn),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun DeveloperToolsSubScreen(
    viewModel: ConnectionViewModel,
    pingSection: @Composable () -> Unit,
    onBack: () -> Unit,
    onDisableDeveloperTools: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeChannel by viewModel.selectedChannel.collectAsState()
    val esp32Stats by viewModel.usbEsp32TransportStats.collectAsState()
    val dictStatus by viewModel.keyboardDictionaryStatus.collectAsState()
    val scrollState = rememberPersistentSettingsScrollState(SettingsTabId.ABOUT, viewModel)

    // Seguridad: al salir de Herramientas de desarrollo detener cualquier prueba activa de movimiento.
    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopConstantSpeedMotionTest()
        }
    }

    val activeChannelLabel = stringResource(
        when (activeChannel) {
            ConnectionChannel.USB_ESP32_HID -> R.string.channel_usb_esp32_hid
            ConnectionChannel.USB_WINDOWS_RECEIVER -> R.string.channel_usb_windows_receiver
            ConnectionChannel.BLUETOOTH -> R.string.channel_bluetooth
            ConnectionChannel.WIFI -> R.string.channel_wifi
            ConnectionChannel.USB_ROOT_HID -> R.string.channel_usb_root_hid
        }
    )

    Column(
        modifier = modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Barra de retorno a Acerca de
        val backCd = stringResource(R.string.dev_tools_back_cd)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = backCd },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "‹",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.dev_tools_title),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.dev_tools_ping_target, activeChannelLabel),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Grupo 1: Diagnóstico de movimiento constante del puntero (Bluetooth / Wi-Fi / HID)
        Text(
            text = stringResource(R.string.dev_tools_group_pointer),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        ConstantSpeedDiagnosticCard(viewModel = viewModel)

        // Grupo 2: Prueba de latencia (Ping) explícita
        Text(
            text = stringResource(R.string.dev_tools_group_latency),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        pingSection()

        // Grupo 3: Métricas de transporte directo ESP32-S3 USB HID
        Text(
            text = stringResource(R.string.dev_tools_group_esp32),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (activeChannel != ConnectionChannel.USB_ESP32_HID) {
                    Text(
                        text = stringResource(R.string.dev_tools_esp32_not_active, activeChannelLabel),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val metricsText = buildString {
                    append("Firmware=${esp32Stats.firmwareVersion ?: "-"} | mounted=${if (esp32Stats.isHidMountedOnHost) 1 else 0} | DTR/RTS off=${esp32Stats.dtrRtsDeasserted}")
                    append("\nUART ACK=${esp32Stats.uartAcknowledgedCommands} | Queue drops=${esp32Stats.queueOverflowDrops}")
                    append("\nRTT: PING=${esp32Stats.lastPingRttMs ?: "-"} ms | STATUS=${esp32Stats.lastStatusRttMs ?: "-"} ms")
                    append("\nHeld: buttons=${esp32Stats.heldMouseButtonsCount} | modHID=0x%02X".format(esp32Stats.heldHidModifierMask))
                    append("\nKeyboard Dict: $dictStatus")
                    esp32Stats.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        append("\nLast error=$err")
                    }
                }
                Text(
                    text = metricsText,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = viewModel::runUsbEsp32Ch343Diagnostic,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = "PING / STATUS (ESP32-S3)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Botón para desactivar Herramientas de desarrollo
        OutlinedButton(
            onClick = onDisableDeveloperTools,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = AndroidRemoteThemeTokens.colors.statusError
            )
        ) {
            Text(
                text = stringResource(R.string.about_dev_disable_btn),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

/**
 * Pantalla obligatoria de aceptación del Acuerdo de Licencia de Usuario Final (EULA)
 * en el primer inicio de KeyNexo+ (Fase D.5.4.1).
 * - Sin conexión y almacenamiento estrictamente local.
 * - Impide activar cualquier transporte de control remoto hasta aceptación afirmativa.
 * - Botones grandes y accesibles para operación con una sola mano en temas claro y oscuro.
 */
@Composable
fun EulaFirstLaunchScreen(
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activeLocale = LocalConfiguration.current.locales.get(0) ?: Locale.getDefault()
    val eulaText = remember(context, activeLocale) {
        EulaAcceptanceManager.loadEulaTextFromAssets(context.assets, activeLocale)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = KeyNexoBranding.APP_NAME,
            fontSize = 26.sp,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = stringResource(R.string.eula_title),
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.eula_subtitle),
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                Text(
                    text = eulaText,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Button(
            onClick = onAccept,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(
                text = stringResource(R.string.eula_btn_accept),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }

        OutlinedButton(
            onClick = onDecline,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = AndroidRemoteThemeTokens.colors.statusError
            )
        ) {
            Text(
                text = stringResource(R.string.eula_btn_decline),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
