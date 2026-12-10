package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.NorixColors

@OptIn(ExperimentalTextApi::class)
@Composable
fun NorixLogo(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    showText: Boolean = true,
    showTagline: Boolean = false,
    taglineText: String? = null
) {
    val resolvedTagline = taglineText ?: stringResource(R.string.app_tagline)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start
    ) {
        NorixIcon(size = size)
        if (showText) {
            Spacer(modifier = Modifier.width(size * 0.28f))
            Column(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "NORIX",
                    style = TextStyle(
                        brush = Brush.linearGradient(
                            colors = listOf(NorixColors.accent, NorixColors.primaryLight)
                        ),
                        fontSize = (size.value * 0.52f).sp,
                        lineHeight = (size.value * 0.58f).sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.6.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (showTagline) {
                    Text(
                        text = resolvedTagline,
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = NorixColors.primaryLight.copy(alpha = 0.88f),
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun NorixIcon(
    modifier: Modifier = Modifier,
    size: Dp = 80.dp
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val corner = CornerRadius(w * 0.26f, h * 0.26f)

        // Deep obsidian badge surface matching launcher background
        drawRoundRect(
            color = Color(0xFF080F21),
            topLeft = Offset(w * 0.04f, h * 0.04f),
            size = Size(w * 0.92f, h * 0.92f),
            cornerRadius = corner
        )

        // Subtle luminous rim
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(
                    NorixColors.accent.copy(alpha = 0.72f),
                    NorixColors.primary.copy(alpha = 0.72f)
                ),
                start = Offset(0f, 0f),
                end = Offset(w, h)
            ),
            topLeft = Offset(w * 0.04f, h * 0.04f),
            size = Size(w * 0.92f, h * 0.92f),
            cornerRadius = corner,
            style = Stroke(width = (w * 0.045f).coerceAtLeast(1.5f))
        )

        // Protective cyan horizon arc
        val arcPath = Path().apply {
            moveTo(w * 0.24f, h * 0.34f)
            quadraticTo(w * 0.50f, h * 0.17f, w * 0.76f, h * 0.34f)
        }
        drawPath(
            path = arcPath,
            color = NorixColors.accent,
            style = Stroke(
                width = (w * 0.055f).coerceAtLeast(1.8f),
                cap = StrokeCap.Round
            )
        )

        // Clean continuous geometric 'N' monogram
        val nPath = Path().apply {
            moveTo(w * 0.31f, h * 0.74f)
            lineTo(w * 0.31f, h * 0.44f)
            lineTo(w * 0.69f, h * 0.74f)
            lineTo(w * 0.69f, h * 0.44f)
        }
        drawPath(
            path = nPath,
            brush = Brush.linearGradient(
                colors = listOf(NorixColors.accent, NorixColors.primaryLight),
                start = Offset(w * 0.30f, h * 0.44f),
                end = Offset(w * 0.70f, h * 0.74f)
            ),
            style = Stroke(
                width = (w * 0.11f).coerceAtLeast(2.5f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}
