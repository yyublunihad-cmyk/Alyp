package io.alyp.mobile

import java.util.PriorityQueue
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class AlypSuggestion(
    val message: String,
    val targetLabel: String?,
    val directionX: Float?,
    val directionY: Float?,
    val aimX: Float?,
    val aimY: Float?,
    val attack: Boolean,
    val path: List<NormalizedPoint>
)

data class NormalizedPoint(val x: Float, val y: Float)

internal data class NavigationGrid(
    val width: Int,
    val height: Int,
    val costs: FloatArray
) {
    init {
        require(width > 0 && height > 0 && costs.size == width * height)
    }

    operator fun get(x: Int, y: Int): Float = costs[y * width + x]
}

internal data class GridCell(val x: Int, val y: Int)

object NavigationEngine {
    private val blockers = setOf(1, 3, 4, 5, 6, 13)

    fun suggest(analysis: AlypFrameAnalysis, screenRatio: Float): AlypSuggestion {
        require(screenRatio > 0f && screenRatio.isFinite()) { "Invalid screen ratio." }
        val player = analysis.detections
            .filter { it.label == "player" }
            .maxByOrNull { it.score }
            ?: return AlypSuggestion(
                "Player not detected", null, null, null, null, null, false, emptyList()
            )
        val target = chooseTarget(analysis.detections, player, screenRatio)
        val grid = navigationGrid(
            analysis.terrain,
            analysis.terrainWidth,
            analysis.terrainHeight,
            screenRatio
        )
        val origin = cell(player.x, player.y, grid)
        val destination = target?.let { cell(it.x, it.y, grid) }
            ?: cell(0.5f, 0.5f, grid)
        val path = findPath(grid, origin, destination)
        val direction = path.getOrNull(1)?.let {
            val dx = (it.x - origin.x) * screenRatio
            val dy = (it.y - origin.y).toFloat()
            val length = hypot(dx.toDouble(), dy.toDouble())
            if (length > 1e-5) {
                (dx / length).toFloat() to (dy / length).toFloat()
            } else {
                null
            }
        }
        val distance = target?.let {
            hypot((it.x - player.x) * screenRatio, it.y - player.y)
        }
        val aim = if (target?.label == "enemy" && distance != null && distance > 1e-5) {
            val dx = (target.x - player.x) * screenRatio
            val dy = target.y - player.y
            val length = hypot(dx.toDouble(), dy.toDouble())
            (dx / length).toFloat() to (dy / length).toFloat()
        } else {
            null
        }
        val hasLineOfSight = target?.label == "enemy" &&
            hasLineOfSight(analysis, player, target)
        return AlypSuggestion(
            message = if (target == null) "Exploring" else "Approaching ${target.label}",
            targetLabel = target?.label,
            directionX = direction?.first,
            directionY = direction?.second,
            aimX = aim?.first,
            aimY = aim?.second,
            attack = target?.label == "enemy" && distance != null &&
                distance <= ATTACK_REACH && hasLineOfSight,
            path = path.map {
                NormalizedPoint((it.x + 0.5f) / grid.width, (it.y + 0.5f) / grid.height)
            }
        )
    }

    internal fun navigationGrid(
        terrain: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        ratio: Float
    ): NavigationGrid {
        require(sourceWidth > 0 && sourceHeight > 0 &&
            terrain.size == sourceWidth * sourceHeight
        ) { "Invalid terrain dimensions." }
        val width = max(12, round(40 * ratio).toInt())
        val height = 40
        val horizontal = samplingAreas(sourceWidth, width)
        val vertical = samplingAreas(sourceHeight, height)
        val coverage = FloatArray(width * height)
        val costs = FloatArray(width * height)

        for (y in 0 until height) {
            val areaY = vertical[y]
            for (x in 0 until width) {
                val areaX = horizontal[x]
                var wall = 0f
                var cost = 0f
                for (sourceY in areaY.first..areaY.last) {
                    val wy = areaY.weight(sourceY)
                    for (sourceX in areaX.first..areaX.last) {
                        val weight = wy * areaX.weight(sourceX)
                        val label = terrain[sourceY * sourceWidth + sourceX]
                        if (label in blockers) wall += weight
                        cost += movementCost(label) * weight
                    }
                }
                coverage[y * width + x] = wall
                costs[y * width + x] = cost
            }
        }

        val result = costs.copyOf()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                val blocked = coverage[index] > FOOTPRINT_THRESHOLD ||
                    (y > 0 && coverage[index - width] > FOOTPRINT_THRESHOLD) ||
                    (y + 1 < height && coverage[index + width] > FOOTPRINT_THRESHOLD) ||
                    (x > 0 && coverage[index - 1] > FOOTPRINT_THRESHOLD) ||
                    (x + 1 < width && coverage[index + 1] > FOOTPRINT_THRESHOLD)
                result[index] = if (blocked) 0f else max(result[index], 1f)
            }
        }
        return NavigationGrid(width, height, result)
    }

    internal fun findPath(grid: NavigationGrid, start: GridCell, goal: GridCell): List<GridCell> {
        require(inside(grid, start) && inside(grid, goal)) { "Route point outside terrain grid." }
        val left = goal.x
        val right = goal.x
        val top = goal.y
        val bottom = goal.y
        val originIndex = start.y * grid.width + start.x
        val goalIndex = goal.y * grid.width + goal.x
        if (originIndex == goalIndex) return listOf(start)

        val score = FloatArray(grid.costs.size) { Float.POSITIVE_INFINITY }
        val parent = IntArray(grid.costs.size) { -1 }
        val open = PriorityQueue(compareBy<QueueEntry> { it.estimate }.thenBy { it.index })
        score[originIndex] = 0f
        open += QueueEntry(originIndex, heuristic(start.x, start.y, left, right, top, bottom))
        var closest = originIndex
        var remaining = Long.MAX_VALUE

        while (open.isNotEmpty()) {
            val entry = open.remove()
            val index = entry.index
            val x = index % grid.width
            val y = index / grid.width
            val currentScore = score[index]
            if (entry.estimate > currentScore + heuristic(x, y, left, right, top, bottom)) continue
            if (index == goalIndex) {
                closest = index
                break
            }

            val dx = x - left
            val dy = y - top
            val distance = dx.toLong() * dx + dy.toLong() * dy
            if (distance < remaining) {
                remaining = distance
                closest = index
            }

            fun advance(nextX: Int, nextY: Int, movement: Float) {
                if (nextX !in 0 until grid.width || nextY !in 0 until grid.height) return
                val nextIndex = nextY * grid.width + nextX
                val nextCost = grid[nextX, nextY]
                if (nextCost < 1f) return
                val candidateScore = currentScore + movement * nextCost
                if (candidateScore >= score[nextIndex]) return
                score[nextIndex] = candidateScore
                parent[nextIndex] = index
                val estimate = candidateScore + heuristic(nextX, nextY, left, right, top, bottom)
                open += QueueEntry(nextIndex, estimate)
            }

            val west = if (x > 0) grid[x - 1, y] else 0f
            val east = if (x + 1 < grid.width) grid[x + 1, y] else 0f
            if (y > 0 && grid[x, y - 1] >= 1f) {
                if (west >= 1f && grid[x - 1, y - 1] >= 1f) advance(x - 1, y - 1, DIAGONAL)
                advance(x, y - 1, 1f)
                if (east >= 1f && grid[x + 1, y - 1] >= 1f) advance(x + 1, y - 1, DIAGONAL)
            }
            if (west >= 1f) advance(x - 1, y, 1f)
            if (east >= 1f) advance(x + 1, y, 1f)
            if (y + 1 < grid.height && grid[x, y + 1] >= 1f) {
                if (west >= 1f && grid[x - 1, y + 1] >= 1f) advance(x - 1, y + 1, DIAGONAL)
                advance(x, y + 1, 1f)
                if (east >= 1f && grid[x + 1, y + 1] >= 1f) advance(x + 1, y + 1, DIAGONAL)
            }
        }
        return unwind(parent, closest, grid.width)
    }

    internal fun hasLineOfSight(
        analysis: AlypFrameAnalysis,
        start: AlypDetection,
        end: AlypDetection
    ): Boolean {
        val width = analysis.terrainWidth
        val height = analysis.terrainHeight
        var x = cell(start.x, width)
        var y = cell(start.y, height)
        val endX = cell(end.x, width)
        val endY = cell(end.y, height)
        val dx = kotlin.math.abs(endX - x)
        val dy = kotlin.math.abs(endY - y)
        val stepX = (endX > x).compareTo(endX < x)
        val stepY = (endY > y).compareTo(endY < y)
        val twiceDx = 2L * dx
        val twiceDy = 2L * dy
        var crossing = dy.toLong() - dx

        fun blocked(checkX: Int, checkY: Int): Boolean =
            analysis.terrain[checkY * width + checkX] in SHOT_BLOCKERS

        while (x != endX || y != endY) {
            if (crossing == 0L) {
                if (blocked(x + stepX, y) || blocked(x, y + stepY)) return false
                x += stepX
                y += stepY
                crossing += twiceDy - twiceDx
            } else if (crossing < 0L) {
                x += stepX
                crossing += twiceDy
            } else {
                y += stepY
                crossing -= twiceDx
            }
            if (blocked(x, y)) return false
        }
        return true
    }

    private fun chooseTarget(
        detections: List<AlypDetection>,
        player: AlypDetection,
        ratio: Float
    ): AlypDetection? {
        val enemies = detections.filter { it.label == "enemy" }
        val targets = if (enemies.isNotEmpty()) {
            enemies
        } else {
            detections.filter { it.label in OBJECTIVE_LABELS }
        }
        return targets.minByOrNull {
            hypot((it.x - player.x) * ratio, it.y - player.y)
        }
    }

    private fun cell(x: Float, y: Float, grid: NavigationGrid) = GridCell(
        (x * grid.width).toInt().coerceIn(0, grid.width - 1),
        (y * grid.height).toInt().coerceIn(0, grid.height - 1)
    )

    private fun cell(value: Float, size: Int) =
        (value * size).toInt().coerceIn(0, size - 1)

    private fun inside(grid: NavigationGrid, cell: GridCell) =
        cell.x in 0 until grid.width && cell.y in 0 until grid.height

    private fun unwind(parent: IntArray, destination: Int, width: Int): List<GridCell> {
        val path = mutableListOf<GridCell>()
        var index = destination
        while (index >= 0) {
            path += GridCell(index % width, index / width)
            index = parent[index]
        }
        path.reverse()
        return path
    }

    private fun heuristic(x: Int, y: Int, left: Int, right: Int, top: Int, bottom: Int): Float {
        val dx = max(0, max(left - x, x - right))
        val dy = max(0, max(top - y, y - bottom))
        return max(dx, dy) + OCTILE * min(dx, dy)
    }

    private fun movementCost(label: Int): Float = when (label) {
        11 -> 2f
        12 -> 8f
        UNKNOWN_TERRAIN -> 3f
        else -> 1f
    }

    private fun samplingAreas(source: Int, destination: Int): List<SamplingArea> {
        val scale = source.toDouble() / destination
        return (0 until destination).map { index ->
            val left = index * scale
            val right = left + scale
            val span = min(scale, source - left)
            var first = kotlin.math.floor(left).toInt()
            var last = min(source - 1, kotlin.math.floor(right).toInt())
            fun overlap(pixel: Int) =
                min(min(pixel + 1.0, right), source.toDouble()) - max(pixel.toDouble(), left)
            if (overlap(first) <= AREA_EPSILON) first++
            if (overlap(last) <= AREA_EPSILON) last--
            SamplingArea(
                first,
                last,
                (overlap(first) / span).toFloat(),
                (1.0 / span).toFloat(),
                (overlap(last) / span).toFloat()
            )
        }
    }

    private data class SamplingArea(
        val first: Int,
        val last: Int,
        val lead: Float,
        val middle: Float,
        val tail: Float
    ) {
        fun weight(index: Int): Float = when (index) {
            first -> lead
            last -> tail
            else -> middle
        }
    }

    private data class QueueEntry(val index: Int, val estimate: Float)

    private val OBJECTIVE_LABELS = setOf("ball", "power_cube", "box")
    private val SHOT_BLOCKERS = setOf(1, 5, 6, 13)
    private const val UNKNOWN_TERRAIN = 255
    private const val FOOTPRINT_THRESHOLD = 0.25f
    private const val AREA_EPSILON = 1e-3
    private const val DIAGONAL = 1.41421356f
    private const val OCTILE = 0.41421356f
    private const val ATTACK_REACH = 0.43f
}
