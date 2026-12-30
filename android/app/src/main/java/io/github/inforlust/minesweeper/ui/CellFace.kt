package io.github.inforlust.minesweeper.ui

import io.github.inforlust.minesweeper.game.Board
import io.github.inforlust.minesweeper.game.CellState
import io.github.inforlust.minesweeper.game.GameStatus

/** 1 マスの見た目。これが同じなら、そのマスは描き直さなくてよい。number は周りの地雷の数 */
internal enum class CellFace(val number: Int = 0) {
    HIDDEN, FLAG, WRONG_FLAG, MINE, EXPLODED,
    BLANK, N1(1), N2(2), N3(3), N4(4), N5(5), N6(6), N7(7), N8(8);

    /** 開いていない(浮き上がっている)マスか */
    val isClosed: Boolean get() = this == HIDDEN || this == FLAG || this == WRONG_FLAG
    /** 数字や記号が何も載らないマスか */
    val isPlain: Boolean get() = this == HIDDEN || this == BLANK
}

internal fun Board.face(index: Int): CellFace = when (state(index)) {
    CellState.HIDDEN -> CellFace.HIDDEN
    CellState.FLAGGED -> if (status == GameStatus.LOST && !isMine(index)) CellFace.WRONG_FLAG else CellFace.FLAG
    CellState.REVEALED -> when {
        explodedIndex == index -> CellFace.EXPLODED
        isMine(index) -> CellFace.MINE
        else -> CellFace.entries[CellFace.BLANK.ordinal + adjacentMines(index)]
    }
}
