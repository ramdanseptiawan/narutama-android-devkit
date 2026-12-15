package id.narutama.devkit.feature.workspace

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

sealed interface WorkspaceDevicePosture {
    data object Normal : WorkspaceDevicePosture
    data class BookPosture(val hingeWidthDp: Dp, val hingeLeftRatio: Float) : WorkspaceDevicePosture
    data class TabletopPosture(val hingeHeightDp: Dp, val hingeTopRatio: Float) : WorkspaceDevicePosture
}

@Composable
fun rememberWorkspaceDevicePosture(): State<WorkspaceDevicePosture> {
    val context = LocalContext.current
    val density = LocalDensity.current
    val activity = context.findActivity()
    return produceState<WorkspaceDevicePosture>(initialValue = WorkspaceDevicePosture.Normal, activity, density) {
        if (activity == null) {
            value = WorkspaceDevicePosture.Normal
            return@produceState
        }
        val tracker = WindowInfoTracker.getOrCreate(activity)
        tracker.windowLayoutInfo(activity).collect { layoutInfo ->
            val folding = layoutInfo.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
            value = if (folding != null && (folding.isSeparating || folding.state == FoldingFeature.State.HALF_OPENED)) {
                val bounds = folding.bounds
                val metrics = activity.resources.displayMetrics
                if (folding.orientation == FoldingFeature.Orientation.VERTICAL) {
                    val widthDp = with(density) { bounds.width().toDp().coerceAtLeast(8.dp) }
                    val ratio = (bounds.left.toFloat() / metrics.widthPixels.coerceAtLeast(1)).coerceIn(0.32f, 0.68f)
                    WorkspaceDevicePosture.BookPosture(hingeWidthDp = widthDp, hingeLeftRatio = ratio)
                } else {
                    val heightDp = with(density) { bounds.height().toDp().coerceAtLeast(8.dp) }
                    val ratio = (bounds.top.toFloat() / metrics.heightPixels.coerceAtLeast(1)).coerceIn(0.32f, 0.68f)
                    WorkspaceDevicePosture.TabletopPosture(hingeHeightDp = heightDp, hingeTopRatio = ratio)
                }
            } else {
                WorkspaceDevicePosture.Normal
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
