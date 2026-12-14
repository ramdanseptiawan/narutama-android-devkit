package id.narutama.devkit.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Custom precision vector icon set for Narutama Android DevKit (Obsidian Forge v2).
 * Built on a unified 24x24 grid with consistent 1.8dp rounded strokes for crisp
 * legibility across dense mobile IDE toolbars and Samsung DeX displays.
 */
object NarutamaIcons {

    private fun strokeIcon(
        name: String,
        strokeWidth: Float = 1.8f,
        block: PathBuilder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block
        )
    }.build()

    val Projects: ImageVector by lazy {
        strokeIcon("Projects") {
            // Top-left workspace folder + stacked card
            moveTo(3f, 7f)
            curveTo(3f, 5.9f, 3.9f, 5f, 5f, 5f)
            horizontalLineTo(9.5f)
            lineTo(11.5f, 7.5f)
            horizontalLineTo(19f)
            curveTo(20.1f, 7.5f, 21f, 8.4f, 21f, 9.5f)
            verticalLineTo(17.5f)
            curveTo(21f, 18.6f, 20.1f, 19.5f, 19f, 19.5f)
            horizontalLineTo(5f)
            curveTo(3.9f, 19.5f, 3f, 18.6f, 3f, 17.5f)
            close()
            moveTo(7.5f, 13.5f)
            horizontalLineTo(13.5f)
        }
    }

    val IdeCode: ImageVector by lazy {
        strokeIcon("IdeCode") {
            moveTo(8f, 7f)
            lineTo(3f, 12f)
            lineTo(8f, 17f)
            moveTo(16f, 7f)
            lineTo(21f, 12f)
            lineTo(16f, 17f)
            moveTo(13.5f, 5.5f)
            lineTo(10.5f, 18.5f)
        }
    }

    val TerminalPty: ImageVector by lazy {
        strokeIcon("TerminalPty") {
            // Rounded terminal frame
            moveTo(4f, 5f)
            horizontalLineTo(20f)
            curveTo(21.1f, 5f, 22f, 5.9f, 22f, 7f)
            verticalLineTo(17f)
            curveTo(22f, 18.1f, 21.1f, 19f, 20f, 19f)
            horizontalLineTo(4f)
            curveTo(2.9f, 19f, 2f, 18.1f, 2f, 17f)
            verticalLineTo(7f)
            curveTo(2f, 5.9f, 2.9f, 5f, 4f, 5f)
            close()
            // Prompt >_
            moveTo(6.5f, 9.5f)
            lineTo(9.5f, 12f)
            lineTo(6.5f, 14.5f)
            moveTo(12f, 14.5f)
            horizontalLineTo(17f)
        }
    }

    val AiAgents: ImageVector by lazy {
        strokeIcon("AiAgents") {
            // Geometric hexagonal agent core + nodes
            moveTo(12f, 3.5f)
            lineTo(19f, 7.5f)
            verticalLineTo(16.5f)
            lineTo(12f, 20.5f)
            lineTo(5f, 16.5f)
            verticalLineTo(7.5f)
            close()
            moveTo(9f, 10.5f)
            lineTo(11f, 12f)
            lineTo(9f, 13.5f)
            moveTo(13f, 13.5f)
            horizontalLineTo(15.5f)
        }
    }

    val Environment: ImageVector by lazy {
        strokeIcon("Environment") {
            // ARM64 CPU chip
            moveTo(7f, 7f)
            horizontalLineTo(17f)
            verticalLineTo(17f)
            horizontalLineTo(7f)
            close()
            moveTo(10f, 10f)
            horizontalLineTo(14f)
            verticalLineTo(14f)
            horizontalLineTo(10f)
            close()
            // Pins
            moveTo(9.5f, 3.5f); verticalLineTo(7f)
            moveTo(14.5f, 3.5f); verticalLineTo(7f)
            moveTo(9.5f, 17f); verticalLineTo(20.5f)
            moveTo(14.5f, 17f); verticalLineTo(20.5f)
            moveTo(3.5f, 9.5f); horizontalLineTo(7f)
            moveTo(3.5f, 14.5f); horizontalLineTo(7f)
            moveTo(17f, 9.5f); horizontalLineTo(20.5f)
            moveTo(17f, 14.5f); horizontalLineTo(20.5f)
        }
    }

    val Settings: ImageVector by lazy {
        strokeIcon("Settings") {
            // Precision horizontal equalizer sliders
            moveTo(4f, 6.5f); horizontalLineTo(10f)
            moveTo(14f, 6.5f); horizontalLineTo(20f)
            moveTo(10f, 4.5f); verticalLineTo(8.5f)

            moveTo(4f, 12f); horizontalLineTo(14f)
            moveTo(18f, 12f); horizontalLineTo(20f)
            moveTo(14f, 10f); verticalLineTo(14f)

            moveTo(4f, 17.5f); horizontalLineTo(7f)
            moveTo(11f, 17.5f); horizontalLineTo(20f)
            moveTo(7f, 15.5f); verticalLineTo(19.5f)
        }
    }

    val Build: ImageVector by lazy {
        strokeIcon("Build") {
            // Precision anvil / hammer build mark
            moveTo(14.5f, 4.5f)
            lineTo(19.5f, 9.5f)
            lineTo(16.5f, 12.5f)
            lineTo(11.5f, 7.5f)
            close()
            moveTo(12.5f, 8.5f)
            lineTo(4.5f, 16.5f)
            lineTo(7.5f, 19.5f)
            lineTo(15.5f, 11.5f)
        }
    }

    val GitBranch: ImageVector by lazy {
        strokeIcon("GitBranch") {
            // Main trunk
            moveTo(7f, 6f); verticalLineTo(18f)
            // Nodes as tiny diamond/squares via crisp arcs
            moveTo(5.2f, 5.5f); horizontalLineTo(8.8f); verticalLineTo(8.5f); horizontalLineTo(5.2f); close()
            moveTo(5.2f, 15.5f); horizontalLineTo(8.8f); verticalLineTo(18.5f); horizontalLineTo(5.2f); close()
            moveTo(15.2f, 7.5f); horizontalLineTo(18.8f); verticalLineTo(10.5f); horizontalLineTo(15.2f); close()
            // Branch curve
            moveTo(17f, 10.5f)
            curveTo(17f, 14f, 13f, 15f, 7f, 15f)
        }
    }

    val PlayRun: ImageVector by lazy {
        ImageVector.Builder(
            name = "PlayRun",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.4f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7.5f, 5.5f)
                lineTo(18.5f, 12f)
                lineTo(7.5f, 18.5f)
                close()
            }
        }.build()
    }

    val StopSquare: ImageVector by lazy {
        ImageVector.Builder(
            name = "StopSquare",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.4f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.5f, 6.5f)
                horizontalLineTo(17.5f)
                verticalLineTo(17.5f)
                horizontalLineTo(6.5f)
                close()
            }
        }.build()
    }

    val ShieldTrust: ImageVector by lazy {
        strokeIcon("ShieldTrust") {
            moveTo(12f, 3f)
            lineTo(19f, 6f)
            verticalLineTo(11.5f)
            curveTo(19f, 16f, 15.8f, 19.6f, 12f, 21f)
            curveTo(8.2f, 19.6f, 5f, 16f, 5f, 11.5f)
            verticalLineTo(6f)
            close()
            moveTo(9f, 12f)
            lineTo(11.2f, 14.2f)
            lineTo(15.5f, 9.8f)
        }
    }

    val AlertTriangle: ImageVector by lazy {
        strokeIcon("AlertTriangle") {
            moveTo(12f, 4f)
            lineTo(21f, 19.5f)
            horizontalLineTo(3f)
            close()
            moveTo(12f, 10f); verticalLineTo(13.8f)
            moveTo(12f, 16.8f); verticalLineTo(17f)
        }
    }

    val SearchCommand: ImageVector by lazy {
        strokeIcon("SearchCommand") {
            moveTo(10.5f, 4.5f)
            curveTo(13.8f, 4.5f, 16.5f, 7.2f, 16.5f, 10.5f)
            curveTo(16.5f, 13.8f, 13.8f, 16.5f, 10.5f, 16.5f)
            curveTo(7.2f, 16.5f, 4.5f, 13.8f, 4.5f, 10.5f)
            curveTo(4.5f, 7.2f, 7.2f, 4.5f, 10.5f, 4.5f)
            close()
            moveTo(15.2f, 15.2f)
            lineTo(20f, 20f)
        }
    }

    val SearchInFiles: ImageVector by lazy {
        strokeIcon("SearchInFiles") {
            moveTo(5f, 4f); horizontalLineTo(13f); lineTo(17f, 8f); verticalLineTo(12f)
            moveTo(5f, 4f); verticalLineTo(20f); horizontalLineTo(11f)
            moveTo(15.5f, 14f)
            curveTo(17.4f, 14f, 19f, 15.6f, 19f, 17.5f)
            curveTo(19f, 19.4f, 17.4f, 21f, 15.5f, 21f)
            curveTo(13.6f, 21f, 12f, 19.4f, 12f, 17.5f)
            curveTo(12f, 15.6f, 13.6f, 14f, 15.5f, 14f)
            close()
            moveTo(18.2f, 20.2f); lineTo(20.5f, 22f)
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("Folder") {
            moveTo(3f, 6.5f)
            curveTo(3f, 5.7f, 3.7f, 5f, 4.5f, 5f)
            horizontalLineTo(9.2f)
            lineTo(11f, 7.2f)
            horizontalLineTo(19.5f)
            curveTo(20.3f, 7.2f, 21f, 7.9f, 21f, 8.7f)
            verticalLineTo(17.5f)
            curveTo(21f, 18.3f, 20.3f, 19f, 19.5f, 19f)
            horizontalLineTo(4.5f)
            curveTo(3.7f, 19f, 3f, 18.3f, 3f, 17.5f)
            close()
        }
    }

    val FileCode: ImageVector by lazy {
        strokeIcon("FileCode") {
            moveTo(6f, 3.5f)
            horizontalLineTo(14f)
            lineTo(18.5f, 8f)
            verticalLineTo(20.5f)
            horizontalLineTo(6f)
            close()
            moveTo(14f, 3.5f); verticalLineTo(8f); horizontalLineTo(18.5f)
            moveTo(9.5f, 13f); horizontalLineTo(14.5f)
            moveTo(9.5f, 16.5f); horizontalLineTo(13f)
        }
    }

    val FileNew: ImageVector by lazy {
        strokeIcon("FileNew") {
            moveTo(6f, 3.5f); horizontalLineTo(14f); lineTo(18.5f, 8f); verticalLineTo(20.5f); horizontalLineTo(6f); close()
            moveTo(12f, 11.5f); verticalLineTo(17.5f)
            moveTo(9f, 14.5f); horizontalLineTo(15f)
        }
    }

    val FolderNew: ImageVector by lazy {
        strokeIcon("FolderNew") {
            moveTo(3f, 6.5f); horizontalLineTo(9.2f); lineTo(11f, 8.5f); horizontalLineTo(21f)
            verticalLineTo(18.5f); horizontalLineTo(3f); close()
            moveTo(12f, 11.5f); verticalLineTo(16f)
            moveTo(9.8f, 13.8f); horizontalLineTo(14.2f)
        }
    }

    val CloneRepo: ImageVector by lazy {
        strokeIcon("CloneRepo") {
            moveTo(12f, 4f); verticalLineTo(14.5f)
            moveTo(8f, 10.5f); lineTo(12f, 14.5f); lineTo(16f, 10.5f)
            moveTo(4f, 16.5f); verticalLineTo(19f); horizontalLineTo(20f); verticalLineTo(16.5f)
        }
    }

    val ImportZip: ImageVector by lazy {
        strokeIcon("ImportZip") {
            moveTo(4f, 5f); horizontalLineTo(20f); verticalLineTo(9f); horizontalLineTo(4f); close()
            moveTo(5.5f, 9f); verticalLineTo(19f); horizontalLineTo(18.5f); verticalLineTo(9f)
            moveTo(10f, 13f); horizontalLineTo(14f)
        }
    }

    val ExportSaf: ImageVector by lazy {
        strokeIcon("ExportSaf") {
            moveTo(12f, 15f); verticalLineTo(4.5f)
            moveTo(8f, 8.5f); lineTo(12f, 4.5f); lineTo(16f, 8.5f)
            moveTo(4f, 15.5f); verticalLineTo(19f); horizontalLineTo(20f); verticalLineTo(15.5f)
        }
    }

    val InstallApk: ImageVector by lazy {
        strokeIcon("InstallApk") {
            moveTo(7f, 3f); horizontalLineTo(17f); verticalLineTo(21f); horizontalLineTo(7f); close()
            moveTo(12f, 8f); verticalLineTo(14.5f)
            moveTo(9.5f, 12f); lineTo(12f, 14.5f); lineTo(14.5f, 12f)
            moveTo(10.5f, 18f); horizontalLineTo(13.5f)
        }
    }

    val Logcat: ImageVector by lazy {
        strokeIcon("Logcat") {
            moveTo(4f, 6f); horizontalLineTo(20f)
            moveTo(4f, 11f); horizontalLineTo(14f)
            moveTo(4f, 16f); horizontalLineTo(11f)
            moveTo(15.5f, 14.5f); lineTo(17.5f, 18f); lineTo(20.5f, 12.5f)
        }
    }

    val Outline: ImageVector by lazy {
        strokeIcon("Outline") {
            moveTo(4f, 6f); horizontalLineTo(18f)
            moveTo(8f, 11f); horizontalLineTo(20f)
            moveTo(8f, 16f); horizontalLineTo(16f)
            moveTo(4f, 11f); verticalLineTo(16f)
        }
    }

    val Doctor: ImageVector by lazy {
        strokeIcon("Doctor") {
            moveTo(3f, 12f); horizontalLineTo(7f); lineTo(9.5f, 6.5f)
            lineTo(13.5f, 17.5f); lineTo(16f, 12f); horizontalLineTo(21f)
        }
    }

    val MoreHorizontal: ImageVector by lazy {
        strokeIcon("MoreHorizontal", strokeWidth = 2.4f) {
            moveTo(5.5f, 12f); horizontalLineTo(5.6f)
            moveTo(12f, 12f); horizontalLineTo(12.1f)
            moveTo(18.5f, 12f); horizontalLineTo(18.6f)
        }
    }

    val Back: ImageVector by lazy {
        strokeIcon("Back") {
            moveTo(15f, 6f)
            lineTo(9f, 12f)
            lineTo(15f, 18f)
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("Close") {
            moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
            moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
        }
    }

    val Save: ImageVector by lazy {
        strokeIcon("Save") {
            moveTo(5f, 4f); horizontalLineTo(16f); lineTo(19.5f, 7.5f); verticalLineTo(20f); horizontalLineTo(5f); close()
            moveTo(8f, 4f); verticalLineTo(9f); horizontalLineTo(14.5f); verticalLineTo(4f)
            moveTo(8f, 20f); verticalLineTo(14f); horizontalLineTo(16f); verticalLineTo(20f)
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("Copy") {
            moveTo(9f, 9f); horizontalLineTo(19f); verticalLineTo(19f); horizontalLineTo(9f); close()
            moveTo(5f, 15f); verticalLineTo(5f); horizontalLineTo(15f)
        }
    }

    val Refresh: ImageVector by lazy {
        strokeIcon("Refresh") {
            moveTo(19f, 12f)
            curveTo(19f, 15.9f, 15.9f, 19f, 12f, 19f)
            curveTo(8.1f, 19f, 5f, 15.9f, 5f, 12f)
            curveTo(5f, 8.1f, 8.1f, 5f, 12f, 5f)
            curveTo(14.5f, 5f, 16.7f, 6.3f, 18f, 8.3f)
            moveTo(18.5f, 4.5f); verticalLineTo(8.5f); horizontalLineTo(14.5f)
        }
    }

    val History: ImageVector by lazy {
        strokeIcon("History") {
            moveTo(12f, 5f)
            curveTo(15.9f, 5f, 19f, 8.1f, 19f, 12f)
            curveTo(19f, 15.9f, 15.9f, 19f, 12f, 19f)
            curveTo(8.1f, 19f, 5f, 15.9f, 5f, 12f)
            moveTo(12f, 8.5f); verticalLineTo(12.2f); lineTo(14.8f, 14f)
            moveTo(5f, 7f); verticalLineTo(11f); horizontalLineTo(9f)
        }
    }

    val StageAll: ImageVector by lazy {
        strokeIcon("StageAll") {
            moveTo(3.5f, 12.5f); lineTo(7.5f, 16.5f); lineTo(14.5f, 8.5f)
            moveTo(11.5f, 16.5f); lineTo(20.5f, 7.5f)
        }
    }

    val Discard: ImageVector by lazy {
        strokeIcon("Discard") {
            moveTo(7f, 8f); lineTo(3.5f, 11.5f); lineTo(7f, 15f)
            moveTo(4f, 11.5f); horizontalLineTo(14.5f)
            curveTo(17.5f, 11.5f, 19.5f, 13.5f, 19.5f, 16f)
            curveTo(19.5f, 18f, 18f, 19.5f, 15.5f, 19.5f)
            horizontalLineTo(11f)
        }
    }

    val Undo: ImageVector by lazy {
        strokeIcon("Undo") {
            moveTo(8f, 7f); lineTo(4f, 11f); lineTo(8f, 15f)
            moveTo(4.5f, 11f); horizontalLineTo(15f)
            curveTo(17.8f, 11f, 20f, 13f, 20f, 15.5f)
            curveTo(20f, 17.5f, 18.5f, 19f, 16.5f, 19f)
        }
    }

    val Redo: ImageVector by lazy {
        strokeIcon("Redo") {
            moveTo(16f, 7f); lineTo(20f, 11f); lineTo(16f, 15f)
            moveTo(19.5f, 11f); horizontalLineTo(9f)
            curveTo(6.2f, 11f, 4f, 13f, 4f, 15.5f)
            curveTo(4f, 17.5f, 5.5f, 19f, 7.5f, 19f)
        }
    }

    val GoToLine: ImageVector by lazy {
        strokeIcon("GoToLine") {
            moveTo(9f, 4.5f); lineTo(7f, 19.5f)
            moveTo(17f, 4.5f); lineTo(15f, 19.5f)
            moveTo(4.5f, 9.5f); horizontalLineTo(19.5f)
            moveTo(3.5f, 14.5f); horizontalLineTo(18.5f)
        }
    }

    val Trash: ImageVector by lazy {
        strokeIcon("Trash") {
            moveTo(4.5f, 7f); horizontalLineTo(19.5f)
            moveTo(9.5f, 4.5f); horizontalLineTo(14.5f)
            moveTo(6.5f, 7f); verticalLineTo(19.5f); horizontalLineTo(17.5f); verticalLineTo(7f)
            moveTo(10f, 11f); verticalLineTo(16f)
            moveTo(14f, 11f); verticalLineTo(16f)
        }
    }

    val Edit: ImageVector by lazy {
        strokeIcon("Edit") {
            moveTo(4f, 20f); horizontalLineTo(8f); lineTo(19f, 9f); lineTo(15f, 5f); lineTo(4f, 16f); close()
        }
    }

    val Plus: ImageVector by lazy {
        strokeIcon("Plus") {
            moveTo(12f, 5f); verticalLineTo(19f)
            moveTo(5f, 12f); horizontalLineTo(19f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight") {
            moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown") {
            moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
        }
    }

    val ChevronUp: ImageVector by lazy {
        strokeIcon("ChevronUp") {
            moveTo(6f, 15f); lineTo(12f, 9f); lineTo(18f, 15f)
        }
    }

    val SidebarToggle: ImageVector by lazy {
        strokeIcon("SidebarToggle") {
            moveTo(3.5f, 5f); horizontalLineTo(20.5f); verticalLineTo(19f); horizontalLineTo(3.5f); close()
            moveTo(9.5f, 5f); verticalLineTo(19f)
        }
    }

    val ExternalLink: ImageVector by lazy {
        strokeIcon("ExternalLink") {
            moveTo(14f, 4.5f); horizontalLineTo(19.5f); verticalLineTo(10f)
            moveTo(10.5f, 13.5f); lineTo(19.5f, 4.5f)
            moveTo(17.5f, 14f); verticalLineTo(19.5f); horizontalLineTo(4.5f); verticalLineTo(6.5f); horizontalLineTo(10f)
        }
    }
}
