package id.narutama.devkit.core.designsystem

import android.app.Activity
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import id.narutama.devkit.core.model.CompatibilityStatus
import id.narutama.devkit.core.model.DeviceTelemetry
import id.narutama.devkit.core.model.HealthStatus
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.preferences.DevKitThemeMode

@Immutable
data class ForgeSemanticColors(
    val canvasBg: Color,
    val panelBg: Color,
    val elevatedCardBg: Color,
    val codeGutterBg: Color,
    val hairlineBorder: Color,
    val emeraldVerified: Color,
    val emeraldBg: Color,
    val cyanFocus: Color,
    val cyanBg: Color,
    val amberWarning: Color,
    val amberBg: Color,
    val coralError: Color,
    val coralBg: Color,
    val violetGit: Color,
    val violetBg: Color,
    val mutedText: Color,
    val codeType: Color = Color(0xFF7DD3FC),
    val diffBg: Color = Color(0xFF080B11),
    val diffContextText: Color = Color(0xFFCBD5E1)
)

val LocalForgeColors = staticCompositionLocalOf {
    ForgeSemanticColors(
        canvasBg = Color(0xFF0A0D12),
        panelBg = Color(0xFF11161F),
        elevatedCardBg = Color(0xFF161C27),
        codeGutterBg = Color(0xFF080B10),
        hairlineBorder = Color(0xFF222C3D),
        emeraldVerified = Color(0xFF10B981),
        emeraldBg = Color(0xFF0A2920),
        cyanFocus = Color(0xFF38BDF8),
        cyanBg = Color(0xFF0C283C),
        amberWarning = Color(0xFFF59E0B),
        amberBg = Color(0xFF2B1E08),
        coralError = Color(0xFFF43F5E),
        coralBg = Color(0xFF2F0F19),
        violetGit = Color(0xFFA78BFA),
        violetBg = Color(0xFF1F1736),
        mutedText = Color(0xFF8092AD)
    )
}

private val ObsidianDarkScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF04131D),
    primaryContainer = Color(0xFF0C283C),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF10B981),
    onSecondary = Color(0xFF021D14),
    secondaryContainer = Color(0xFF0A2920),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFFA78BFA),
    background = Color(0xFF0A0D12),
    onBackground = Color(0xFFE8EEF8),
    surface = Color(0xFF11161F),
    onSurface = Color(0xFFE8EEF8),
    surfaceVariant = Color(0xFF1D2534),
    onSurfaceVariant = Color(0xFFB4C2D8),
    surfaceContainer = Color(0xFF161C27),
    surfaceContainerHigh = Color(0xFF1D2534),
    outline = Color(0xFF33435C),
    outlineVariant = Color(0xFF222C3D),
    error = Color(0xFFF43F5E),
    onError = Color(0xFFFFFFFF)
)

private val AmoledBlackScheme = ObsidianDarkScheme.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF07090E),
    surfaceContainer = Color(0xFF0D1118),
    surfaceVariant = Color(0xFF141A24),
    outlineVariant = Color(0xFF1B2330)
)

private val DaylightStudioScheme = lightColorScheme(
    primary = Color(0xFF0369A1),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF082F49),
    secondary = Color(0xFF059669),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD1FAE5),
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = Color(0xFF6D28D9),
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEEF2F8),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainer = Color(0xFFF1F5F9),
    surfaceContainerHigh = Color(0xFFE8EEF5),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFE11D48),
    onError = Color(0xFFFFFFFF)
)

val LocalHapticsEnabled = staticCompositionLocalOf { true }

enum class ForgeHapticType {
    TICK,
    CONFIRM,
    REJECT
}

object NarutamaHaptics {
    fun perform(view: View, enabled: Boolean, type: ForgeHapticType) {
        if (!enabled) return
        val constant = when (type) {
            ForgeHapticType.TICK -> HapticFeedbackConstants.CLOCK_TICK
            ForgeHapticType.CONFIRM -> HapticFeedbackConstants.CONFIRM
            ForgeHapticType.REJECT -> HapticFeedbackConstants.REJECT
        }
        view.performHapticFeedback(constant)
    }
}

val NarutamaSansFont = FontFamily(
    Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans_medium, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold)
)

val NarutamaMonoFont = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
)

private val ForgeTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = NarutamaSansFont,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.2.sp
    ),
    labelSmall = TextStyle(
        fontFamily = NarutamaMonoFont,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun NarutamaDevKitTheme(
    themeMode: DevKitThemeMode = DevKitThemeMode.OBSIDIAN_DARK,
    hapticsEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val isLight = themeMode == DevKitThemeMode.STUDIO_LIGHT
    val colorScheme = when (themeMode) {
        DevKitThemeMode.OBSIDIAN_DARK -> ObsidianDarkScheme
        DevKitThemeMode.AMOLED_BLACK -> AmoledBlackScheme
        DevKitThemeMode.STUDIO_LIGHT -> DaylightStudioScheme
    }
    val forgeColors = when (themeMode) {
        DevKitThemeMode.STUDIO_LIGHT -> ForgeSemanticColors(
            canvasBg = Color(0xFFF5F7FB),
            panelBg = Color(0xFFFFFFFF),
            elevatedCardBg = Color(0xFFFFFFFF),
            codeGutterBg = Color(0xFFF1F5F9),
            hairlineBorder = Color(0xFFD7E0EC),
            emeraldVerified = Color(0xFF059669),
            emeraldBg = Color(0xFFD1FAE5),
            cyanFocus = Color(0xFF0284C7),
            cyanBg = Color(0xFFE0F2FE),
            amberWarning = Color(0xFFD97706),
            amberBg = Color(0xFFFEF3C7),
            coralError = Color(0xFFE11D48),
            coralBg = Color(0xFFFFE4E6),
            violetGit = Color(0xFF7C3AED),
            violetBg = Color(0xFFEDE9FE),
            mutedText = Color(0xFF52627A),
            codeType = Color(0xFF0369A1),
            diffBg = Color(0xFFF8FAFC),
            diffContextText = Color(0xFF334155)
        )
        DevKitThemeMode.AMOLED_BLACK -> LocalForgeColors.current.copy(
            canvasBg = Color(0xFF000000),
            panelBg = Color(0xFF080B10),
            elevatedCardBg = Color(0xFF0E131C),
            codeGutterBg = Color(0xFF05070B)
        )
        DevKitThemeMode.OBSIDIAN_DARK -> LocalForgeColors.current
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = isLight
            controller.isAppearanceLightNavigationBars = isLight
        }
    }

    CompositionLocalProvider(
        LocalForgeColors provides forgeColors,
        LocalHapticsEnabled provides hapticsEnabled
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ForgeTypography,
            content = content
        )
    }
}

@Composable
fun ForgeCard(
    modifier: Modifier = Modifier,
    accentBorder: Color? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val forge = LocalForgeColors.current
    val shape = RoundedCornerShape(12.dp)
    val baseModifier = if (onClick != null) {
        modifier.clip(shape).clickable(onClick = onClick)
    } else {
        modifier
    }
    Surface(
        modifier = baseModifier,
        shape = shape,
        color = forge.elevatedCardBg,
        border = BorderStroke(1.dp, accentBorder ?: forge.hairlineBorder)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun StatusPill(
    label: String,
    fgColor: Color,
    bgColor: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = true
) {
    Row(
        modifier = modifier
            .semantics { contentDescription = "Status: $label" }
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (showDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(fgColor)
            )
        }
        Text(
            text = label,
            color = fgColor,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun CompatibilityBadge(status: CompatibilityStatus, modifier: Modifier = Modifier) {
    val forge = LocalForgeColors.current
    val (fg, bg) = when (status) {
        CompatibilityStatus.VERIFIED -> forge.emeraldVerified to forge.emeraldBg
        CompatibilityStatus.CANDIDATE -> forge.cyanFocus to forge.cyanBg
        CompatibilityStatus.EXPERIMENTAL -> forge.amberWarning to forge.amberBg
        CompatibilityStatus.UNAVAILABLE, CompatibilityStatus.UNTESTED -> forge.mutedText to MaterialTheme.colorScheme.surfaceVariant
        CompatibilityStatus.BROKEN -> forge.coralError to forge.coralBg
    }
    StatusPill(label = status.badge, fgColor = fg, bgColor = bg, modifier = modifier)
}

@Composable
fun TrustBadge(trustState: TrustState, modifier: Modifier = Modifier) {
    val forge = LocalForgeColors.current
    val (fg, bg) = when (trustState) {
        TrustState.TRUSTED_EXECUTION -> forge.emeraldVerified to forge.emeraldBg
        TrustState.UNTRUSTED_READ_ONLY -> forge.amberWarning to forge.amberBg
        TrustState.REVOKED -> forge.coralError to forge.coralBg
    }
    StatusPill(label = trustState.label, fgColor = fg, bgColor = bg, modifier = modifier)
}

@Composable
fun RuntimeModeBadge(mode: RuntimeMode, modifier: Modifier = Modifier) {
    val forge = LocalForgeColors.current
    val (fg, bg) = when (mode) {
        RuntimeMode.COMPANION_NATIVE -> forge.emeraldVerified to forge.emeraldBg
        RuntimeMode.COMPANION_PROOT -> forge.amberWarning to forge.amberBg
        RuntimeMode.SANDBOX_SIMULATION -> forge.cyanFocus to forge.cyanBg
        RuntimeMode.STANDALONE_RND -> forge.violetGit to forge.violetBg
    }
    StatusPill(label = mode.label, fgColor = fg, bgColor = bg, modifier = modifier)
}

@Composable
fun HealthBadge(status: HealthStatus, modifier: Modifier = Modifier) {
    val forge = LocalForgeColors.current
    val (label, fg, bg) = when (status) {
        HealthStatus.HEALTHY -> Triple("Healthy", forge.emeraldVerified, forge.emeraldBg)
        HealthStatus.WARNING -> Triple("Attention", forge.amberWarning, forge.amberBg)
        HealthStatus.FAILED -> Triple("Failed", forge.coralError, forge.coralBg)
        HealthStatus.UNTESTED -> Triple("Untested", forge.mutedText, MaterialTheme.colorScheme.surfaceVariant)
    }
    StatusPill(label = label, fgColor = fg, bgColor = bg, modifier = modifier)
}

@Composable
fun TelemetryStatusBar(
    telemetry: DeviceTelemetry,
    runtimeMode: RuntimeMode,
    modifier: Modifier = Modifier,
    onEnvironmentClick: () -> Unit = {}
) {
    val forge = LocalForgeColors.current
    val isWarning = telemetry.isLowMemoryWarning || telemetry.isLowStorageWarning ||
        !telemetry.thermalStatusLabel.equals("Nominal", ignoreCase = true) || !telemetry.isArm64Supported
    val statusColor = if (isWarning) forge.amberWarning else forge.emeraldVerified
    val bgColor = if (isWarning) forge.amberBg else forge.panelBg
    val borderColor = if (isWarning) forge.amberWarning.copy(alpha = 0.45f) else forge.hairlineBorder
    val availGb = String.format(java.util.Locale.getDefault(), "%.1f", telemetry.availableRamMiB / 1024.0)
    val totalGb = (telemetry.totalRamMiB / 1024).coerceAtLeast(1)
    val freeGb = telemetry.freeStorageMiB / 1024

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onEnvironmentClick),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = runtimeMode.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = "RAM $availGb/${totalGb} GB · ${freeGb} GB · ${telemetry.thermalStatusLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Draggable horizontal 2-pane workspace container optimized for Tablet, Foldable, and Samsung DeX
 * (prd.md §7.2; architecture.md §14).
 */
@Composable
fun AdjustableHorizontalSplitPane(
    modifier: Modifier = Modifier,
    initialLeftWeight: Float = 0.56f,
    minWeight: Float = 0.28f,
    maxWeight: Float = 0.75f,
    leftPane: @Composable () -> Unit,
    rightPane: @Composable () -> Unit
) {
    val forge = LocalForgeColors.current
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    var leftFraction by remember { mutableFloatStateOf(initialLeftWeight) }
    var containerWidthPx by remember { mutableFloatStateOf(1100f) }
    var lastDetentCenter by remember { mutableFloatStateOf(-1f) }

    Row(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                if (size.width > 0) containerWidthPx = size.width.toFloat()
            }
    ) {
        Box(
            modifier = Modifier
                .weight(leftFraction)
                .fillMaxHeight()
        ) {
            leftPane()
        }

        Box(
            modifier = Modifier
                .width(24.dp)
                .fillMaxHeight()
                .semantics { contentDescription = "Resize workspace split pane" }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        val deltaFraction = dragAmount / containerWidthPx.coerceAtLeast(320f)
                        val raw = (leftFraction + deltaFraction).coerceIn(minWeight, maxWeight)
                        val snapped = if (kotlin.math.abs(raw - 0.50f) < 0.012f) {
                            if (lastDetentCenter != 0.50f) {
                                NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                                lastDetentCenter = 0.50f
                            }
                            0.50f
                        } else {
                            if (kotlin.math.abs(raw - 0.50f) > 0.025f) lastDetentCenter = -1f
                            raw
                        }
                        leftFraction = snapped
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(forge.hairlineBorder)
            )
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(forge.mutedText.copy(alpha = 0.6f))
            )
        }

        Box(
            modifier = Modifier
                .weight(1f - leftFraction)
                .fillMaxHeight()
        ) {
            rightPane()
        }
    }
}
