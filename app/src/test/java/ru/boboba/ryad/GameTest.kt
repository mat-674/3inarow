package ru.boboba.ryad

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class GameTest {
    @Test fun shuffleAlwaysLeavesPlayableCheckpoint() {
        val game = Game(1)
        var saved = ""
        game.onCheckpoint = { saved = game.saveState() }
        repeat(500) {
            game.shuffle()
            assertTrue(game.findMatches().isEmpty())
            assertNotNull(game.findAnyMove())
            assertEquals(saved, game.saveState())
        }
        assertEquals(game.totalMoves, game.movesLeft)
    }

    @Test fun outOfBoundsSwapsCannotWrapToTheNextRow() {
        val game = Game(1)
        val save = game.saveState()
        assertFalse(game.trySwap(0, 0, -1, 0))
        assertFalse(game.trySwap(0, N - 1, 0, N))
        assertEquals(Phase.IDLE, game.phase)
        assertEquals(save, game.saveState())
    }

    @Test fun invalidCheckpointDoesNotReplaceBoard() {
        val game = Game(1)
        val save = game.saveState()
        for (bad in listOf(save.dropLast(1), save.dropLast(1) + '~', save.dropLast(1) + (33 + TYPES).toChar(),
            save.replaceFirst("|0|0|", "|0|-1|"), save.replaceFirst("1|", "0|"))) {
            assertNull(parseCkpt(bad))
            assertFalse(game.applyState(bad))
            assertEquals(save, game.saveState())
        }
    }

    @Test fun restoreDeadBoardFromLegacySave() {
        val game = Game(2)
        val dead = CharArray(N * N) { (33 + (it % N + it / N) % TYPES).toChar() }.concatToString()
        assertTrue(game.applyState("2|0|120|19|5000|0|$dead"))
        assertNotNull(game.findAnyMove())
        assertTrue(game.findMatches().isEmpty())
        assertEquals(120, game.score)
        assertEquals(19, game.movesLeft)
    }

    @Test fun settledMoveRoundTrips() {
        val game = Game(3)
        val (r, c, r2, c2) = game.findAnyMove()!!
        assertTrue(game.trySwap(r, c, r2, c2))
        assertEquals("", game.saveState())
        repeat(2000) { if (!game.canAcceptInput()) game.step(1f / 60) }
        val save = game.saveState()
        val restored = Game(3)
        assertTrue(restored.applyState(save))
        assertEquals(game.totalMoves - 1, restored.movesLeft)
        assertEquals(save, restored.saveState())
    }

    @Test fun concurrentPreviewsStayConsistent() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val plans = (0..11).map { i -> pool.submit<LevelPlan> { LevelGen.cached(4, Difficulty.entries[i % 3]) } }
                .map { it.get() }
            plans.forEachIndexed { index, plan ->
                assertArrayEquals(plans.first().board, plan.board)
                assertEquals(Difficulty.entries[index % 3], plan.difficulty)
                assertEquals(plans[index % 3].target, plan.target)
            }
            assertTrue(plans[0].target < plans[1].target && plans[1].target < plans[2].target)
        } finally {
            pool.shutdownNow()
        }
    }
}
