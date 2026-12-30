package io.github.inforlust.minesweeper.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import io.github.inforlust.minesweeper.game.Board
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardViewTest {
    private fun ultra() = BoardViewport(64, 64, Density(3f), 0f).apply { setViewSize(1179f, 1800f) }

    private fun IntRect.covers(o: IntRect) = left <= o.left && top <= o.top && right >= o.right && bottom >= o.bottom

    /** 描いておく範囲は見えている範囲を含み、盤面の外に出ず、画面の 1.5 倍角を超えない */
    @Test
    fun recordedWindowCoversWhatIsVisible() {
        val v = ultra()
        for (step in 0..400) {
            v.panBy(-(step % 37).toFloat() * 1.3f, -(step % 53).toFloat() * 1.7f)
            val visible = v.window()
            val recorded = v.window(0.25f)
            assertTrue(recorded.covers(visible))
            assertTrue(recorded.left >= 0 && recorded.top >= 0)
            assertTrue(recorded.right <= 64 * v.pitch + v.padding * 2 && recorded.bottom <= 64 * v.pitch + v.padding * 2)
            assertTrue(recorded.width <= 1179 * 1.5f + 2 && recorded.height <= 1800 * 1.5f + 2)
        }
    }

    /** 余白の内側のスクロールなら、描いておいた範囲で足りる */
    @Test
    fun scrollingInsideTheMarginNeedsNoRedraw() {
        val v = ultra()
        v.panBy(-1000f, -1000f)
        val recorded = v.window(0.25f)
        v.panBy(-290f, 440f)
        assertTrue(recorded.covers(v.window()))
        v.panBy(-20f, 0f)
        assertFalse(recorded.covers(v.window()))
    }

    /** 分割表示などで画面の大きさが変わっても、描いておく範囲は新しい画面をおおう */
    @Test
    fun windowFollowsTheViewSize() {
        val v = ultra()
        v.panBy(-2000f, -2000f)
        val old = v.window(0.25f)
        for ((w, h) in listOf(1179f to 2900f, 2400f to 1000f, 600f to 700f)) {
            v.setViewSize(w, h)
            val visible = v.window()
            assertTrue(v.window(0.25f).covers(visible))
            assertTrue(visible.width in (w - 1).toInt()..(w + 2).toInt() && visible.height in (h - 1).toInt()..(h + 2).toInt())
        }
        v.setViewSize(1179f, 2900f)
        assertFalse(old.covers(v.window()))
    }

    /** 盤面が画面に収まるときは、盤面全体が範囲になる */
    @Test
    fun smallBoardIsRecordedWhole() {
        val v = BoardViewport(9, 9, Density(3f), 0f).apply { setViewSize(1179f, 1800f) }
        assertEquals(v.window(), v.window(0.25f))
        assertEquals(0, v.window().left)
        assertEquals(0, v.window().top)
    }

    @Test
    fun pinchingEndsWithTheGesture() {
        val v = ultra()
        v.beginPinch()
        v.pinchBy(1.5f, Offset(500f, 500f))
        assertTrue(v.pinching)
        v.endPinch()
        assertFalse(v.pinching)
    }

    /** 見た目(CellFace)が盤面の状態どおりになる。配置は BoardTest と同じ盤面コード */
    @Test
    fun facesFollowTheBoard() {
        val b = Board(9, 9, 10, 0x1A2B3C4D5E6F7081uL)
        b.reveal(40)
        assertEquals(CellFace.BLANK, b.face(40))
        assertEquals(CellFace.N1, b.face(3 * 9 + 1))
        assertEquals(CellFace.N2, b.face(1 * 9 + 4))
        assertEquals(CellFace.HIDDEN, b.face(0))
        b.toggleFlag(4) // 地雷
        b.toggleFlag(0) // 地雷ではない
        assertEquals(CellFace.FLAG, b.face(4))
        assertEquals(CellFace.FLAG, b.face(0))
        b.reveal(9)
        assertEquals(CellFace.EXPLODED, b.face(9))
        assertEquals(CellFace.MINE, b.face(2 * 9 + 3))
        assertEquals(CellFace.FLAG, b.face(4))
        assertEquals(CellFace.WRONG_FLAG, b.face(0))
    }
}
