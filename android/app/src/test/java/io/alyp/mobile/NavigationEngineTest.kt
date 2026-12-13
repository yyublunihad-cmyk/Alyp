package io.alyp.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationEngineTest {
    @Test
    fun routesAroundBlockedTerrain() {
        val grid = NavigationGrid(5, 5, FloatArray(25) { 1f })
        for (y in 0 until 4) grid.costs[y * grid.width + 2] = 0f

        val path = NavigationEngine.findPath(grid, GridCell(1, 1), GridCell(3, 1))

        assertEquals(GridCell(3, 1), path.last())
        assertTrue(path.size > 3)
        assertTrue(path.all { grid[it.x, it.y] >= 1f })
    }

    @Test
    fun suggestsApproachingNearestEnemy() {
        val analysis = AlypFrameAnalysis(
            detections = listOf(
                detection("player", 0.9f, 0.2f, 0.5f),
                detection("enemy", 0.8f, 0.7f, 0.5f),
                detection("enemy", 0.75f, 0.35f, 0.5f)
            ),
            terrain = IntArray(40 * 40),
            terrainWidth = 40,
            terrainHeight = 40
        )

        val suggestion = NavigationEngine.suggest(analysis, 1f)

        assertEquals("enemy", suggestion.targetLabel)
        assertNotNull(suggestion.directionX)
        assertTrue(suggestion.directionX!! > 0f)
        assertTrue(suggestion.attack)
    }

    @Test
    fun waitsWhenPlayerIsNotDetected() {
        val analysis = AlypFrameAnalysis(emptyList(), IntArray(40 * 40), 40, 40)

        val suggestion = NavigationEngine.suggest(analysis, 1f)

        assertEquals("Player not detected", suggestion.message)
        assertEquals(null, suggestion.directionX)
    }

    @Test
    fun blocksShotsThroughWallTerrain() {
        val terrain = IntArray(40 * 40)
        terrain[20 * 40 + 20] = 1
        val player = detection("player", 0.9f, 0.4f, 0.5f)
        val enemy = detection("enemy", 0.9f, 0.6f, 0.5f)
        val analysis = AlypFrameAnalysis(listOf(player, enemy), terrain, 40, 40)

        assertFalse(NavigationEngine.hasLineOfSight(analysis, player, enemy))
        assertFalse(NavigationEngine.suggest(analysis, 1f).attack)
    }

    private fun detection(label: String, score: Float, x: Float, y: Float) = AlypDetection(
        label = label,
        score = score,
        x = x,
        y = y,
        left = x,
        top = y,
        right = x,
        bottom = y
    )
}
