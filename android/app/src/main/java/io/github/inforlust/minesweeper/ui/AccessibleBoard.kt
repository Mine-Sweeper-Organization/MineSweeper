package io.github.inforlust.minesweeper.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.inforlust.minesweeper.game.Board

/** TalkBack(画面読み上げ)がオンかどうか。切り替えにも追従する */
@Composable
fun rememberTalkBackEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var enabled by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

private val CellSize = 46.dp
private val CellGap = 2.dp
private val BoardPadding = 8.dp

/** 見えている列の左右に、余分に作っておく列の数 */
private const val EXTRA_COLUMNS = 2

/**
 * TalkBack 用の盤面。マスを 1 つずつ部品にして、読み上げと操作ができるようにする。
 * 行も列も見えている分だけ作り、見た目の変わらないマスは作り直さないので、Ultra でも重くなりにくい。
 * 上下は一覧、左右は全体を横スクロール。TalkBack で選んだマスへは自動でスクロールする
 */
@Composable
fun AccessibleBoard(
    board: Board,
    boardVersion: Int,
    flagMode: Boolean,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val horizontal = rememberScrollState()
    val colors = LocalGameColors.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val sprites = remember { PixelSprites() }
    // レトロの数字はドット絵なので、文字は用意しない
    val numbers = remember(colors, measurer, density) {
        if (colors.isBeveled) emptyList() else measureNumbers(colors, 26.sp, measurer, with(density) { 10.dp.toPx() })
    }
    val step = CellSize + CellGap
    val rowWidth = step * board.columns + BoardPadding * 2
    BoxWithConstraints(modifier) {
        val viewWidth = constraints.maxWidth
        val columns by remember(board.columns, viewWidth, density) {
            derivedStateOf {
                val stepPx = with(density) { step.toPx() }
                val start = horizontal.value - with(density) { BoardPadding.toPx() }
                val first = (start / stepPx).toInt() - EXTRA_COLUMNS
                val last = ((start + viewWidth) / stepPx).toInt() + EXTRA_COLUMNS
                first.coerceAtLeast(0)..last.coerceAtMost(board.columns - 1)
            }
        }
        Box(Modifier.horizontalScroll(horizontal)) {
            LazyColumn(Modifier.width(rowWidth).fillMaxHeight().padding(horizontal = BoardPadding)) {
                items(board.rows) { row ->
                    boardVersion // 盤面が変わったら、マスの見た目を調べ直す(作り直すのは変わったマスだけ)
                    Row {
                        Spacer(Modifier.width(step * columns.first))
                        for (column in columns) {
                            val index = row * board.columns + column
                            key(column) {
                                AccessibleCell(board.face(index), row, column, index, board.isActive, flagMode, numbers, sprites, onTap, onLongPress)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 引数がすべて同じなら作り直されない。盤面そのものは渡さないこと(1 マスの変化で全部が作り直される) */
@Composable
private fun AccessibleCell(
    face: CellFace,
    row: Int,
    column: Int,
    index: Int,
    active: Boolean,
    flagMode: Boolean,
    numbers: List<TextLayoutResult>,
    sprites: PixelSprites,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
) {
    val colors = LocalGameColors.current
    val label = "${faceLabel(face)}、${row + 1}行${column + 1}列"
    val hint = if (active) cellHint(face, flagMode) else null
    val secondary = if (active) secondaryActionName(face, flagMode) else null

    Canvas(
        Modifier
            .padding(CellGap / 2)
            .size(CellSize)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                // ダブルタップ(=タップ)の操作。読み上げで「ダブルタップで〜」と案内される
                onClick(label = hint) {
                    onTap(index)
                    true
                }
                // その逆の操作(=長押し)を、アクションから選べるようにする
                if (secondary != null) {
                    customActions = listOf(
                        CustomAccessibilityAction(secondary) {
                            onLongPress(index)
                            true
                        },
                    )
                }
            },
    ) {
        if (colors.isBeveled) {
            drawPixelCell(face, colors, sprites)
            return@Canvas
        }
        val rect = Rect(0f, 0f, size.width, size.height)
        val path = Path().apply { addRoundRect(RoundRect(rect, CornerRadius(size.width * colors.cornerRatio))) }
        if (face.isClosed) {
            drawPath(path, colors.hiddenCell)
            drawNeonEdges(colors, size.width, path)
        } else {
            drawPath(path, if (face == CellFace.EXPLODED) colors.exploded else colors.revealedCell)
            drawPath(path, colors.revealedBorder, style = Stroke(width = 1.dp.toPx()))
        }
        drawCellSymbol(face, rect, colors, numbers)
    }
}

/** 例:「3、5行12列」「旗、2行3列」「未開封、1行1列」の前半(iPhone 版と同じ読み上げ) */
private fun faceLabel(face: CellFace): String = when (face) {
    CellFace.HIDDEN -> "未開封"
    CellFace.FLAG -> "旗"
    CellFace.WRONG_FLAG -> "旗、間違い"
    CellFace.MINE -> "地雷"
    CellFace.EXPLODED -> "地雷、踏んだ"
    CellFace.BLANK -> "空白"
    else -> "${face.number}"
}

private fun cellHint(face: CellFace, flagMode: Boolean): String? = when {
    face == CellFace.HIDDEN -> if (flagMode) "旗を立てる" else "開く"
    face == CellFace.FLAG -> if (flagMode) "旗を外す" else null
    face.number > 0 -> "周りをまとめて開く"
    else -> null
}

private fun secondaryActionName(face: CellFace, flagMode: Boolean): String? = when {
    !face.isClosed -> null
    flagMode -> "開く"
    face == CellFace.FLAG -> "旗を外す"
    else -> "旗を立てる"
}
