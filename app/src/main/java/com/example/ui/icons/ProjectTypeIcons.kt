package com.example.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.example.filesystem.ProjectTemplate

data class ProjectTypeVisual(
    val shortLabel: String,
    val icon: ImageVector
)

/**
 * Maps a stored project type string or template to a concise label and crisp local vector icon.
 */
fun projectTypeVisualFor(rawType: String): ProjectTypeVisual {
    val norm = rawType.trim().lowercase()
    return when {
        "react" in norm || "vite" in norm -> ProjectTypeVisual("React", ProjectTypeIcons.React)
        "html" in norm || "web" in norm || "css" in norm -> ProjectTypeVisual("HTML", ProjectTypeIcons.Html)
        "node" in norm -> ProjectTypeVisual("Node", ProjectTypeIcons.Node)
        "python" in norm -> ProjectTypeVisual("Python", ProjectTypeIcons.Python)
        "kotlin" in norm || "android" in norm -> ProjectTypeVisual("Kotlin", ProjectTypeIcons.Kotlin)
        "typescript" in norm -> ProjectTypeVisual("TypeScript", AppIcons.Code)
        "rust" in norm -> ProjectTypeVisual("Rust", AppIcons.Code)
        "go" == norm -> ProjectTypeVisual("Go", AppIcons.Code)
        "java" in norm -> ProjectTypeVisual("Java", AppIcons.Code)
        else -> ProjectTypeVisual("Empty", AppIcons.FolderOutlined)
    }
}

fun projectTypeVisualFor(template: ProjectTemplate): ProjectTypeVisual = when (template) {
    ProjectTemplate.WEB_STARTER -> ProjectTypeVisual("HTML", ProjectTypeIcons.Html)
    ProjectTemplate.REACT_VITE -> ProjectTypeVisual("React", ProjectTypeIcons.React)
    ProjectTemplate.NODE_API -> ProjectTypeVisual("Node", ProjectTypeIcons.Node)
    ProjectTemplate.PYTHON_APP -> ProjectTypeVisual("Python", ProjectTypeIcons.Python)
    ProjectTemplate.KOTLIN_LIB -> ProjectTypeVisual("Kotlin", ProjectTypeIcons.Kotlin)
    ProjectTemplate.EMPTY -> ProjectTypeVisual("Empty", AppIcons.FolderOutlined)
}

/**
 * Tiny geometric 24dp local vector marks per project type (HTML, React, Node, Python, Kotlin).
 */
object ProjectTypeIcons {

    // HTML: crisp </> angle brackets
    val Html: ImageVector by lazy {
        ImageVector.Builder(
            name = "ProjectHtml",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(8f, 7f)
                lineTo(3f, 12f)
                lineTo(8f, 17f)
                moveTo(16f, 7f)
                lineTo(21f, 12f)
                lineTo(16f, 17f)
                moveTo(13.5f, 5.5f)
                lineTo(10.5f, 18.5f)
            }
        }.build()
    }

    // React: geometric orbital rings + nucleus dot
    val React: ImageVector by lazy {
        ImageVector.Builder(
            name = "ProjectReact",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 10.2f)
                arcTo(1.8f, 1.8f, 0f, true, true, 11.99f, 10.2f)
                close()
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Horizontal ellipse
                moveTo(3f, 12f)
                curveTo(3f, 9.5f, 7f, 8f, 12f, 8f)
                curveTo(17f, 8f, 21f, 9.5f, 21f, 12f)
                curveTo(21f, 14.5f, 17f, 16f, 12f, 16f)
                curveTo(7f, 16f, 3f, 14.5f, 3f, 12f)
                close()
                // Tilted orbit 1
                moveTo(7.5f, 4.2f)
                curveTo(9.8f, 3f, 13.4f, 5.8f, 15.8f, 10f)
                curveTo(18.2f, 14.2f, 18.7f, 18.5f, 16.5f, 19.8f)
                curveTo(14.2f, 21f, 10.6f, 18.2f, 8.2f, 14f)
                curveTo(5.8f, 9.8f, 5.3f, 5.5f, 7.5f, 4.2f)
                close()
                // Tilted orbit 2
                moveTo(16.5f, 4.2f)
                curveTo(18.7f, 5.5f, 18.2f, 9.8f, 15.8f, 14f)
                curveTo(13.4f, 18.2f, 9.8f, 21f, 7.5f, 19.8f)
                curveTo(5.3f, 18.5f, 5.8f, 14.2f, 8.2f, 10f)
                curveTo(10.6f, 5.8f, 14.2f, 3f, 16.5f, 4.2f)
                close()
            }
        }.build()
    }

    // Node: clean isometric hexagon + inner cube spine
    val Node: ImageVector by lazy {
        ImageVector.Builder(
            name = "ProjectNode",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                lineTo(19.8f, 7.5f)
                lineTo(19.8f, 16.5f)
                lineTo(12f, 21f)
                lineTo(4.2f, 16.5f)
                lineTo(4.2f, 7.5f)
                close()
                moveTo(12f, 12f)
                lineTo(12f, 21f)
                moveTo(12f, 12f)
                lineTo(19.8f, 7.5f)
                moveTo(12f, 12f)
                lineTo(4.2f, 7.5f)
            }
        }.build()
    }

    // Python: crisp interlocking twin brackets/blocks
    val Python: ImageVector by lazy {
        ImageVector.Builder(
            name = "ProjectPython",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                // Upper interlocking block
                moveTo(8f, 7f)
                lineTo(8f, 5.5f)
                curveTo(8f, 4.4f, 9.2f, 3.5f, 11.5f, 3.5f)
                lineTo(12.5f, 3.5f)
                curveTo(14.5f, 3.5f, 15.5f, 4.6f, 15.5f, 6.2f)
                lineTo(15.5f, 10f)
                curveTo(15.5f, 11.1f, 14.6f, 12f, 13.5f, 12f)
                lineTo(7f, 12f)
                curveTo(5.3f, 12f, 4f, 13.3f, 4f, 15f)
                lineTo(4f, 16f)
                // Lower interlocking block
                moveTo(16f, 17f)
                lineTo(16f, 18.5f)
                curveTo(16f, 19.6f, 14.8f, 20.5f, 12.5f, 20.5f)
                lineTo(11.5f, 20.5f)
                curveTo(9.5f, 20.5f, 8.5f, 19.4f, 8.5f, 17.8f)
                lineTo(8.5f, 14f)
                curveTo(8.5f, 12.9f, 9.4f, 12f, 10.5f, 12f)
                lineTo(17f, 12f)
                curveTo(18.7f, 12f, 20f, 10.7f, 20f, 9f)
                lineTo(20f, 8f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(10.5f, 6.2f)
                arcTo(1f, 1f, 0f, true, true, 10.49f, 6.2f)
                close()
                moveTo(13.5f, 17.8f)
                arcTo(1f, 1f, 0f, true, true, 13.49f, 17.8f)
                close()
            }
        }.build()
    }

    // Kotlin: geometric K-prism mark
    val Kotlin: ImageVector by lazy {
        ImageVector.Builder(
            name = "ProjectKotlin",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 4.5f)
                lineTo(19.5f, 4.5f)
                lineTo(12f, 12f)
                lineTo(19.5f, 19.5f)
                lineTo(5f, 19.5f)
                close()
                moveTo(5f, 12.5f)
                lineTo(13f, 4.5f)
            }
        }.build()
    }
}
