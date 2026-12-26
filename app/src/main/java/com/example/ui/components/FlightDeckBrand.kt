package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.Hairline
import com.example.ui.theme.InstrumentAmber
import com.example.ui.theme.Midnight
import com.example.ui.theme.WordmarkTextStyle

/**
 * Geometric CodePilot brand mark:
 * A `>` prompt chevron whose upper stroke extends into a swept wing / paper-plane line,
 * rendered in Instrument Amber on a Midnight rounded square.
 */
@Composable
fun CodePilotMark(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    badgeBackground: Color = Midnight,
    badgeBorder: Color = Hairline,
    strokeColor: Color = InstrumentAmber,
    contentDescription: String? = "CodePilot logo"
) {
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics {
            this.contentDescription = contentDescription
            this.role = Role.Image
        }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .size(size)
            .then(semanticsModifier)
    ) {
        val w = this.size.width
        val h = this.size.height
        val s = minOf(w, h)
        val corner = s * 0.24f

        // Midnight rounded square container
        drawRoundRect(
            color = badgeBackground,
            topLeft = Offset.Zero,
            size = Size(w, h),
            cornerRadius = CornerRadius(corner, corner)
        )
        drawRoundRect(
            color = badgeBorder,
            topLeft = Offset(s * 0.02f, s * 0.02f),
            size = Size(w - s * 0.04f, h - s * 0.04f),
            cornerRadius = CornerRadius(corner * 0.92f, corner * 0.92f),
            style = Stroke(width = (s * 0.032f).coerceAtLeast(1f))
        )

        // Coordinate system normalized to the 108x108 adaptive vector geometry
        fun pt(nx: Float, ny: Float) = Offset(w * (nx / 108f), h * (ny / 108f))

        val topLeft = pt(26f, 34f)
        val wingTip = pt(82f, 48f)
        val apex = pt(47f, 54f)
        val bottomLeft = pt(26f, 74f)

        // Subtle inner wing facet fill
        val wingFill = Path().apply {
            moveTo(topLeft.x, topLeft.y)
            lineTo(wingTip.x, wingTip.y)
            lineTo(apex.x, apex.y)
            close()
        }
        drawPath(
            path = wingFill,
            color = strokeColor.copy(alpha = 0.22f)
        )

        // Extended paper-plane wing from upper chevron stroke
        val wingStroke = Path().apply {
            moveTo(topLeft.x, topLeft.y)
            lineTo(wingTip.x, wingTip.y)
            lineTo(apex.x, apex.y)
        }
        drawPath(
            path = wingStroke,
            color = strokeColor,
            style = Stroke(
                width = (s * 0.072f).coerceAtLeast(1.8f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // Prompt chevron ">"
        val chevron = Path().apply {
            moveTo(topLeft.x, topLeft.y)
            lineTo(apex.x, apex.y)
            lineTo(bottomLeft.x, bottomLeft.y)
        }
        drawPath(
            path = chevron,
            color = strokeColor,
            style = Stroke(
                width = (s * 0.078f).coerceAtLeast(2f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
fun CodePilotWordmark(
    modifier: Modifier = Modifier,
    markSize: Dp = 28.dp
) {
    val colors = FlightDeckTheme.colors
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CodePilotMark(
            size = markSize,
            contentDescription = null
        )
        Text(
            text = "CodePilot",
            style = WordmarkTextStyle,
            color = colors.textPrimary,
            maxLines = 1
        )
    }
}
