package com.comfyroid.ui.server

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.comfyroid.data.comfy.GraphLink
import kotlin.math.abs
import kotlin.math.sign

// All unselected paths share one rail. Selected paths leave it to meet the actual
// socket rows and continue offscreen when the other endpoint is outside the list.
internal fun Modifier.nodeConnections(
    layout: NodeFlowLayout,
    state: LazyListState,
    selected: Int?,
    branches: List<NodeRoute>,
    gutter: Dp,
    sockets: Map<GraphLink, Float>,
    colors: List<Color>,
    rail: Color,
    surface: Color,
) = drawWithCache {
    val cardX = gutter.toPx()
    val stroke = 2.dp.toPx()
    val path = Path()
    val arrow = Path()
    val count = branches.maxOfOrNull { it.lane } ?: 1
    val step = (cardX - 21.dp.toPx()).coerceAtLeast(0f) / count
    val bundled = layout.bundles.filter { it.source != selected && it.target != selected }
    onDrawWithContent {
        drawContent()
        val info = state.layoutInfo
        val visible = info.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: return@onDrawWithContent
        val last = visible.last().index
        val bounds = visible.associateBy { it.index }
        fun port(index: Int, link: GraphLink, output: Boolean): Float {
            val item = bounds[index] ?: return if (index < first) -cardX else size.height + cardX
            val top = item.offset + info.beforeContentPadding
            if (index == selected) {
                sockets[link]?.let { return top + minOf(it, item.size - 18.dp.toPx()) }
            }
            return top + if (output) item.size - 18.dp.toPx() else 20.dp.toPx()
        }

        fun drawRoute(route: NodeRoute) {
            if (maxOf(route.source, route.target) < first || minOf(route.source, route.target) > last) return
            val active = route.lane != 0
            val peer = if (selected == route.source) route.target else route.source
            val color = if (active) colors[peer] else rail
            val width = if (active) 2.6.dp.toPx() else stroke
            val x = 2.dp.toPx() + step * route.lane
            val start = port(route.source, route.link, true)
            val end = port(route.target, route.link, false)
            val r = minOf(9.dp.toPx(), abs(end - start) / 2f)
            val dy = sign(end - start) * r

            path.reset()
            path.moveTo(cardX, start)
            path.lineTo(x + r, start)
            path.quadraticTo(x, start, x, start + dy)
            path.lineTo(x, end - dy)
            path.quadraticTo(x, end, x + r, end)
            path.lineTo(cardX - stroke, end)
            if (active) drawPath(path, surface, style = Stroke(width + stroke * 1.6f))
            drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))

            arrow.reset()
            arrow.moveTo(cardX + stroke, end)
            arrow.lineTo(cardX - 2.5f * stroke, end - 2f * stroke)
            arrow.lineTo(cardX - 2.5f * stroke, end + 2f * stroke)
            arrow.close()
            drawPath(arrow, color)
            val origin = Offset(cardX, start)
            drawCircle(surface, 5.5.dp.toPx(), origin)
            drawCircle(color, 4.dp.toPx(), origin)
        }
        clipRect {
            scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                bundled.forEach(::drawRoute)
                branches.forEach(::drawRoute)
            }
        }
    }
}
