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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.comfyroid.data.comfy.GraphLink

private val laneSpacing = 9.dp
internal val NodeFlowLayout.gutter get() = if (laneCount == 0) 0.dp else 20.dp + laneSpacing * (laneCount - 1)

// Use the lazy list's measured offsets, including during flings and card resizing.
// Offscreen endpoints continue through the edge without measuring hidden cards.
internal fun Modifier.nodeConnections(
    layout: NodeFlowLayout,
    state: LazyListState,
    selected: Int?,
    sockets: Map<GraphLink, Float>,
    colors: List<Color>,
    surface: Color,
) = drawWithCache {
    val cardX = layout.gutter.toPx()
    val stroke = 2.dp.toPx()
    val bend = 9.dp.toPx()
    val path = Path()
    val arrow = Path()
    val routes = layout.routesFor(selected)
    val directions = intArrayOf(-1, 1)
    onDrawWithContent {
        drawContent()
        val info = state.layoutInfo
        val visible = info.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: return@onDrawWithContent
        val last = visible.last().index
        val bounds = visible.associateBy { it.index }
        fun port(index: Int, route: NodeRoute? = null, link: GraphLink? = null): Float {
            val item = bounds[index] ?: return if (index < first) -bend * 2 else size.height + bend * 2
            val top = item.offset + info.beforeContentPadding
            if (route == null) return top + item.size - 18.dp.toPx()
            sockets[link]?.let { return top + minOf(it, item.size - 32.dp.toPx()) }
            val parents = layout.sources.getValue(index)
            val space = minOf(item.size.toFloat(), 96.dp.toPx()) - 51.dp.toPx()
            val step = minOf(13.dp.toPx(), space / maxOf(1, parents.size - 1))
            return top + 20.dp.toPx() + parents.indexOf(route.source) * step
        }

        clipRect {
            scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
                for (route in routes) {
                    if (route.first > last || route.last < first) continue
                    val active = selected == route.source || route.sockets.isNotEmpty()
                    val color = colors[route.source]
                    val ink = when {
                        active -> color
                        selected != null -> color.copy(alpha = 0.15f)
                        else -> color.copy(alpha = 0.8f)
                    }
                    val width = if (active) stroke * 1.4f else stroke
                    val lane = route.lane * laneSpacing.toPx() + 2.dp.toPx()
                    val y = port(route.source)
                    val above = route.targets.first() <= route.source
                    val below = route.targets.last() > route.source
                    path.reset()
                    arrow.reset()
                    path.moveTo(cardX, y)
                    path.lineTo(lane + bend, y)
                    if (above && below) path.lineTo(lane, y)

                    for (direction in directions) {
                        if ((direction < 0 && !above) || (direction > 0 && !below)) continue
                        val end = if (direction < 0) route.targets.first() else route.targets.last()
                        val socket = if (direction < 0) route.sockets.firstOrNull() else route.sockets.lastOrNull()
                        val endY = port(end, route, socket)
                        val radius = minOf(bend, kotlin.math.abs(endY - y) / 2f)
                        val dy = direction * radius
                        path.moveTo(lane + bend, y)
                        path.quadraticTo(lane, y, lane, y + dy)
                        path.lineTo(lane, endY - dy)
                        path.quadraticTo(lane, endY, lane + bend, endY)
                        path.lineTo(cardX - stroke, endY)
                    }
                    fun drawInput(targetY: Float, branch: Boolean) {
                        if (branch) {
                            path.moveTo(lane, targetY)
                            path.lineTo(cardX - stroke, targetY)
                        }
                        arrow.moveTo(cardX + stroke, targetY)
                        arrow.lineTo(cardX - 2.5f * stroke, targetY - 2f * stroke)
                        arrow.lineTo(cardX - 2.5f * stroke, targetY + 2f * stroke)
                        arrow.close()
                    }
                    if (route.sockets.isEmpty()) {
                        for (target in route.targets) {
                            if (target in first..last) {
                                drawInput(port(target, route), target != route.first && target != route.last)
                            }
                        }
                    } else {
                        val target = route.targets.single()
                        val end = if (above) route.sockets.first() else route.sockets.last()
                        for (socket in route.sockets) {
                            drawInput(port(target, route, socket), socket != end)
                        }
                    }
                    // A narrow gap at crossings distinguishes them from branches.
                    drawPath(path, surface, style = Stroke(width + stroke * 1.6f))
                    drawPath(path, ink, style = Stroke(width, cap = StrokeCap.Round))
                    drawPath(arrow, ink)
                    val origin = Offset(cardX, y)
                    drawCircle(surface, 5.5.dp.toPx(), origin)
                    drawCircle(ink, 4.dp.toPx(), origin)
                }
            }
        }
    }
}
