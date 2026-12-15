package id.narutama.devkit.core.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont

enum class VisualPreviewKind(val label: String) {
    NONE("None"),
    VECTOR_DRAWABLE("VectorDrawable"),
    XML_LAYOUT("XML Layout"),
    COMPOSE_PREVIEW("@Preview");

    companion object {
        fun detect(relativePath: String, content: String): VisualPreviewKind {
            val normalized = relativePath.replace('\\', '/').lowercase()
            return when {
                normalized.contains("/res/drawable") && normalized.endsWith(".xml") && content.contains("<vector") ->
                    VECTOR_DRAWABLE
                normalized.contains("/res/layout") && normalized.endsWith(".xml") ->
                    XML_LAYOUT
                normalized.endsWith(".kt") && content.contains("@Preview") ->
                    COMPOSE_PREVIEW
                else -> NONE
            }
        }
    }
}

data class ParsedVectorPath(
    val pathData: String,
    val fillColorArgb: Long?,
    val strokeColorArgb: Long?,
    val strokeWidth: Float,
    val fillAlpha: Float
)

data class ParsedVectorDrawable(
    val viewportWidth: Float,
    val viewportHeight: Float,
    val paths: List<ParsedVectorPath>
)

data class XmlLayoutNode(
    val tag: String,
    val id: String?,
    val text: String?,
    val orientation: String?,
    val depth: Int
)

data class ComposePreviewAnnotation(
    val previewName: String,
    val functionName: String,
    val paramsSummary: String,
    val line: Int
)

object VisualPreviewParsers {
    private val viewportWRegex = Regex("""android:viewportWidth\s*=\s*"([0-9.]+)"""")
    private val viewportHRegex = Regex("""android:viewportHeight\s*=\s*"([0-9.]+)"""")
    private val pathTagRegex = Regex("""<path\b([^>]*?)/?>""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val pathDataRegex = Regex("""android:pathData\s*=\s*"([^"]+)"""")
    private val fillColorRegex = Regex("""android:fillColor\s*=\s*"(#[0-9A-Fa-f]{3,8})"""")
    private val strokeColorRegex = Regex("""android:strokeColor\s*=\s*"(#[0-9A-Fa-f]{3,8})"""")
    private val strokeWidthRegex = Regex("""android:strokeWidth\s*=\s*"([0-9.]+)"""")
    private val fillAlphaRegex = Regex("""android:fillAlpha\s*=\s*"([0-9.]+)"""")

    private val xmlOpenTagRegex = Regex("""<(/?)([A-Za-z0-9_.-]+)([^>]*?)(/?)>""")
    private val androidIdRegex = Regex("""android:id\s*=\s*"@\+?id/([^"]+)"""")
    private val androidTextRegex = Regex("""android:text\s*=\s*"([^"]+)"""")
    private val androidOrientationRegex = Regex("""android:orientation\s*=\s*"([^"]+)"""")

    private val previewAnnotRegex = Regex("""@Preview(?:\(([^)]*)\))?""")
    private val previewNameAttrRegex = Regex("""name\s*=\s*"([^"]+)"""")
    private val funDeclRegex = Regex("""fun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

    fun parseVectorDrawable(xml: String): ParsedVectorDrawable? {
        if (!xml.contains("<vector")) return null
        val vw = viewportWRegex.find(xml)?.groupValues?.get(1)?.toFloatOrNull()?.coerceAtLeast(1f) ?: 24f
        val vh = viewportHRegex.find(xml)?.groupValues?.get(1)?.toFloatOrNull()?.coerceAtLeast(1f) ?: 24f
        val paths = pathTagRegex.findAll(xml).mapNotNull { m ->
            val attrs = m.groupValues[1]
            val d = pathDataRegex.find(attrs)?.groupValues?.get(1) ?: return@mapNotNull null
            ParsedVectorPath(
                pathData = d,
                fillColorArgb = fillColorRegex.find(attrs)?.groupValues?.get(1)?.let(::parseHexColorArgb),
                strokeColorArgb = strokeColorRegex.find(attrs)?.groupValues?.get(1)?.let(::parseHexColorArgb),
                strokeWidth = strokeWidthRegex.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f,
                fillAlpha = fillAlphaRegex.find(attrs)?.groupValues?.get(1)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
            )
        }.toList()
        return ParsedVectorDrawable(viewportWidth = vw, viewportHeight = vh, paths = paths)
    }

    fun parseHexColorArgb(hex: String): Long? {
        val raw = hex.removePrefix("#")
        return when (raw.length) {
            3 -> {
                val r = raw[0].toString().repeat(2)
                val g = raw[1].toString().repeat(2)
                val b = raw[2].toString().repeat(2)
                "FF$r$g$b".toLongOrNull(16)
            }
            6 -> "FF$raw".toLongOrNull(16)
            8 -> raw.toLongOrNull(16)
            else -> null
        }
    }

    fun parseXmlLayoutHierarchy(xml: String): List<XmlLayoutNode> {
        val nodes = ArrayList<XmlLayoutNode>()
        var depth = 0
        xmlOpenTagRegex.findAll(xml).forEach { m ->
            val isClosing = m.groupValues[1] == "/"
            val tag = m.groupValues[2]
            val attrs = m.groupValues[3]
            val isSelfClosing = m.groupValues[4] == "/"
            if (tag.startsWith("?") || tag.startsWith("!")) return@forEach
            if (isClosing) {
                depth = (depth - 1).coerceAtLeast(0)
            } else {
                nodes += XmlLayoutNode(
                    tag = tag.substringAfterLast('.'),
                    id = androidIdRegex.find(attrs)?.groupValues?.get(1),
                    text = androidTextRegex.find(attrs)?.groupValues?.get(1),
                    orientation = androidOrientationRegex.find(attrs)?.groupValues?.get(1),
                    depth = depth
                )
                if (!isSelfClosing) depth++
            }
        }
        return nodes
    }

    fun parseComposePreviews(kotlinSource: String): List<ComposePreviewAnnotation> {
        val results = ArrayList<ComposePreviewAnnotation>()
        val lines = kotlinSource.lines()
        var idx = 0
        while (idx < lines.size) {
            val line = lines[idx]
            val pm = previewAnnotRegex.find(line)
            if (pm != null) {
                val params = pm.groupValues[1].trim()
                val explicitName = previewNameAttrRegex.find(params)?.groupValues?.get(1)
                var fnName: String? = null
                var fnLine = idx + 1
                for (lookahead in idx until (idx + 8).coerceAtMost(lines.size)) {
                    val fm = funDeclRegex.find(lines[lookahead])
                    if (fm != null) {
                        fnName = fm.groupValues[1]
                        fnLine = lookahead + 1
                        break
                    }
                }
                if (fnName != null) {
                    results += ComposePreviewAnnotation(
                        previewName = explicitName ?: fnName,
                        functionName = fnName,
                        paramsSummary = params.ifBlank { "default" },
                        line = fnLine
                    )
                }
            }
            idx++
        }
        return results
    }
}

@Composable
fun VisualPreviewInspectorPane(
    relativePath: String,
    content: String,
    modifier: Modifier = Modifier,
    onJumpToLine: (Int) -> Unit = {}
) {
    val forge = LocalForgeColors.current
    val kind = remember(relativePath, content) { VisualPreviewKind.detect(relativePath, content) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(forge.canvasBg)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (kind) {
            VisualPreviewKind.VECTOR_DRAWABLE -> VectorDrawableLivePreview(content = content)
            VisualPreviewKind.XML_LAYOUT -> XmlLayoutBlueprintPreview(content = content)
            VisualPreviewKind.COMPOSE_PREVIEW -> ComposeStaticPreviewInspector(content = content, onJumpToLine = onJumpToLine)
            VisualPreviewKind.NONE -> {
                Text(
                    "Visual preview is available for res/drawable/*.xml, res/layout/*.xml, and @Preview Kotlin files.",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
            }
        }
    }
}

@Composable
private fun VectorDrawableLivePreview(content: String) {
    val forge = LocalForgeColors.current
    val parsed = remember(content) { VisualPreviewParsers.parseVectorDrawable(content) }
    var zoom by remember { mutableFloatStateOf(1f) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Live VectorDrawable Preview", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1f to "1x", 2f to "2x", 3f to "3x").forEach { (scale, label) ->
                val active = zoom == scale
                Surface(
                    onClick = { zoom = scale },
                    shape = RoundedCornerShape(6.dp),
                    color = if (active) forge.cyanBg else forge.elevatedCardBg,
                    border = BorderStroke(1.dp, if (active) forge.cyanFocus else forge.hairlineBorder)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                        color = if (active) forge.cyanFocus else forge.mutedText,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }

    if (parsed == null) {
        Text("Could not parse <vector> XML attributes.", style = MaterialTheme.typography.bodySmall, color = forge.coralError)
        return
    }

    val compiledPaths = remember(parsed) {
        parsed.paths.mapNotNull { p ->
            runCatching { PathParser().parsePathString(p.pathData).toPath() to p }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = forge.panelBg,
        border = BorderStroke(1.dp, forge.hairlineBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            val aspect = (parsed.viewportWidth / parsed.viewportHeight).coerceIn(0.35f, 3f)
            Canvas(
                modifier = Modifier
                    .size((140f * zoom).coerceAtMost(280f).dp)
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(8.dp))
            ) {
                // Transparency checkerboard
                val cell = 12.dp.toPx()
                val cols = (size.width / cell).toInt() + 1
                val rows = (size.height / cell).toInt() + 1
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        val dark = (r + c) % 2 == 0
                        drawRect(
                            color = if (dark) Color(0xFF1A2230) else Color(0xFF253042),
                            topLeft = Offset(c * cell, r * cell),
                            size = Size(cell, cell)
                        )
                    }
                }
                val sx = size.width / parsed.viewportWidth
                val sy = size.height / parsed.viewportHeight
                withTransform({ scale(sx, sy, pivot = Offset.Zero) }) {
                    compiledPaths.forEach { (composePath, spec) ->
                        spec.fillColorArgb?.let { argb ->
                            drawPath(
                                path = composePath,
                                color = Color(argb).copy(alpha = spec.fillAlpha)
                            )
                        }
                        if (spec.strokeColorArgb != null && spec.strokeWidth > 0f) {
                            drawPath(
                                path = composePath,
                                color = Color(spec.strokeColorArgb),
                                style = Stroke(width = spec.strokeWidth)
                            )
                        }
                    }
                }
            }
        }
    }

    Text(
        text = "Viewport: ${parsed.viewportWidth.toInt()}×${parsed.viewportHeight.toInt()}  ·  Paths: ${parsed.paths.size}",
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
        color = forge.mutedText
    )
}

@Composable
private fun XmlLayoutBlueprintPreview(content: String) {
    val forge = LocalForgeColors.current
    val nodes = remember(content) { VisualPreviewParsers.parseXmlLayoutHierarchy(content) }
    Text("XML Layout Hierarchy Blueprint (${nodes.size} views)", style = MaterialTheme.typography.titleSmall)
    if (nodes.isEmpty()) {
        Text("No XML view tags found.", style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
        return
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = forge.panelBg,
        border = BorderStroke(1.dp, forge.hairlineBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            nodes.forEach { node ->
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = forge.elevatedCardBg,
                    border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = (node.depth * 14).coerceAtMost(84).dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = node.tag,
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                color = forge.cyanFocus
                            )
                            val meta = listOfNotNull(
                                node.id?.let { "@id/$it" },
                                node.orientation,
                                node.text?.let { "\"$it\"" }
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) {
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                                    color = forge.mutedText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposeStaticPreviewInspector(
    content: String,
    onJumpToLine: (Int) -> Unit
) {
    val forge = LocalForgeColors.current
    val previews = remember(content) { VisualPreviewParsers.parseComposePreviews(content) }
    Text("Compose @Preview Inspector (${previews.size})", style = MaterialTheme.typography.titleSmall)
    if (previews.isEmpty()) {
        Text("No @Preview functions found in this file.", style = MaterialTheme.typography.bodySmall, color = forge.mutedText)
        return
    }
    previews.forEach { item ->
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.hairlineBorder),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onJumpToLine(item.line) }
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.previewName,
                        style = MaterialTheme.typography.titleSmall,
                        color = forge.cyanFocus
                    )
                    Text(
                        text = "Line ${item.line}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                        color = forge.emeraldVerified
                    )
                }
                Text(
                    text = "@Composable fun ${item.functionName}()",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "@Preview(${item.paramsSummary})",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                    color = forge.mutedText
                )
            }
        }
    }
}
