package com.finclave.app.ui.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.finclave.app.ui.theme.AccentAmber
import com.finclave.app.ui.theme.AccentRed

/**
 * One bar per day. Bars after [elapsed] (days still to come) are left out; [reference] draws a
 * dashed line, such as last month's daily average. [labels] go under the chart, spread evenly.
 */
@Composable
fun BarChart(
    values: List<Long>,
    elapsed: Int,
    reference: Long?,
    labels: List<String>,
    description: String,
    modifier: Modifier = Modifier,
) {
    val bar = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceVariant
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    val max = (values.maxOrNull() ?: 0L).coerceAtLeast(reference ?: 0L).coerceAtLeast(1L)
    Column(modifier.semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val slot = size.width / values.size
            val width = (slot * 0.7f).coerceAtLeast(1f)
            values.forEachIndexed { index, value ->
                val x = index * slot + (slot - width) / 2
                if (index >= elapsed) return@forEachIndexed
                // A day with nothing spent still gets a sliver, so the days are countable.
                val height = if (value <= 0) 2.dp.toPx() else (value.toFloat() / max * size.height).coerceAtLeast(2.dp.toPx())
                drawRoundRect(
                    color = if (value <= 0) empty else bar,
                    topLeft = Offset(x, size.height - height),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(2.dp.toPx()),
                )
            }
            if (reference != null && reference > 0) {
                val y = size.height - reference.toFloat() / max * size.height
                drawLine(
                    color = line,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            labels.forEachIndexed { index, label ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = when (index) {
                        0 -> TextAlign.Start
                        labels.lastIndex -> TextAlign.End
                        else -> TextAlign.Center
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** A thin rounded bar filled to [fraction] (0..1). */
@Composable
fun Meter(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(3.dp))
                .background(color),
        )
    }
}

/** Two parts of a whole side by side, such as regular and one-off spending. */
@Composable
fun SplitMeter(first: Long, second: Long, firstColor: Color, secondColor: Color, modifier: Modifier = Modifier) {
    val total = (first + second).coerceAtLeast(1)
    val share = (first.coerceAtLeast(0).toFloat() / total).coerceIn(0f, 1f)
    Row(
        modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(secondColor),
    ) {
        if (share > 0f) Box(Modifier.weight(share).fillMaxHeight().background(firstColor))
        if (share < 1f) Box(Modifier.weight(1f - share).fillMaxHeight())
    }
}

/** Green under 80%, amber from 80%, red at or over the budget. */
@Composable
fun budgetColor(level: Int): Color = when {
    level >= 100 -> AccentRed
    level >= 80 -> AccentAmber
    else -> MaterialTheme.colorScheme.primary
}
