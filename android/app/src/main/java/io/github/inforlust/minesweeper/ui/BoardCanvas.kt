package io.github.inforlust.minesweeper.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Velocity
import io.github.inforlust.minesweeper.game.Board
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// 盤面の表示(iPhone 版 BoardView.swift と同じ考え方)。
// マスごとに部品を作ると 64×64(4,096マス)で重くなるため、
// 盤面は 1 枚のキャンバスにまとめて描き、しかも「画面に見えている範囲+余白」だけを描く。
// 描いた盤面は取っておき、スクロール中はそれをずらすだけにする(BoardRecording)。
// 一本指でスクロール(慣性あり)、二本指で拡大縮小(100% を通るときに一瞬止まる)。

/**
 * 表示位置と拡大率。座標の単位はピクセル。
 * offsetX/offsetY は「画面の左上が盤面のどこにあるか」(iOS の contentOffset と同じ)
 */
class BoardViewport(
    private val rows: Int,
    private val columns: Int,
    density: Density,
    minimumCellDp: Float,
    spacingDp: Float = SPACING_DP,
) {
    private val spacing = with(density) { spacingDp * this.density }
    val padding = with(density) { PADDING_DP * this.density }
    private val minCellPx = minimumCellDp * density.density
    private val maxFitPx = 40f * density.density
    private val floorPx = 20f * density.density
    private val smallestPx = 4f * density.density
    private val largestPx = 96f * density.density

    var viewWidth by mutableFloatStateOf(0f)
        private set
    var viewHeight by mutableFloatStateOf(0f)
        private set
    /** 拡大率。1.0 が 100% */
    var zoom by mutableFloatStateOf(1f)
        private set
    var offsetX by mutableFloatStateOf(0f)
        private set
    var offsetY by mutableFloatStateOf(0f)
        private set

    /** 100% のときのマスの大きさ(画面幅と設定の「マスの大きさ」から決まる) */
    private val baseCell: Float
        get() {
            if (viewWidth <= 0f) return floorPx
            val fit = min((viewWidth - padding * 2 - spacing * (columns - 1)) / columns, maxFitPx)
            // 大きい盤面でも指で押せる大きさ(20dp)を 100% とし、はみ出す分はスクロール
            return max(max(fit, minCellPx), floorPx)
        }

    /** 描くマスの大きさ。レトロ(すき間なし)は画素の整数倍にして、どのマスの縁も同じ太さにする */
    val cell: Float get() = (baseCell * zoom).let { if (spacing == 0f) max(floor(it), 1f) else it }
    val pitch: Float get() = cell + spacing
    private val contentWidth: Float get() = columns * pitch - spacing + padding * 2
    private val contentHeight: Float get() = rows * pitch - spacing + padding * 2

    fun setViewSize(width: Float, height: Float) {
        val first = viewWidth == 0f
        viewWidth = width
        viewHeight = height
        if (first) {
            offsetX = 0f
            offsetY = 0f
        }
        clampOffsets()
    }

    /** 盤面が画面より小さいときは真ん中に置き、大きいときははみ出さない範囲に収める */
    private fun clampOffsets() {
        offsetX = clampAxis(offsetX, contentWidth, viewWidth)
        offsetY = clampAxis(offsetY, contentHeight, viewHeight)
    }

    private fun clampAxis(value: Float, content: Float, view: Float): Float =
        if (content <= view) -(view - content) / 2 else value.coerceIn(0f, content - view)

    /** 指が (dx, dy) 動いたぶん、盤面も同じ向きに動かす */
    fun panBy(dx: Float, dy: Float) {
        offsetX -= dx
        offsetY -= dy
        clampOffsets()
    }

    /**
     * 画面に見えている盤面の範囲(盤面の座標)。
     * margin を付けると、画面の大きさに対するその割合だけ上下左右に広げる(盤面の外には広げない)
     */
    fun window(margin: Float = 0f): IntRect {
        // GPU で扱える画像の大きさ(古い機種で 4096)を超えない範囲で広げる
        val mx = min(viewWidth * margin, max((MAX_WINDOW_PX - viewWidth) / 2, 0f))
        val my = min(viewHeight * margin, max((MAX_WINDOW_PX - viewHeight) / 2, 0f))
        return IntRect(
            left = floor(max(offsetX - mx, 0f)).toInt(),
            top = floor(max(offsetY - my, 0f)).toInt(),
            right = ceil(min(offsetX + viewWidth + mx, contentWidth)).toInt(),
            bottom = ceil(min(offsetY + viewHeight + my, contentHeight)).toInt(),
        )
    }

    /** 画面上の点がどのマスか */
    fun cellAt(viewPoint: Offset): Int? {
        val x = offsetX + viewPoint.x - padding
        val y = offsetY + viewPoint.y - padding
        if (x < 0 || y < 0) return null
        val column = (x / pitch).toInt()
        val row = (y / pitch).toInt()
        if (column >= columns || row >= rows) return null
        return row * columns + column
    }

    private fun clampZoom(value: Float): Float {
        val base = baseCell
        return value.coerceIn(smallestPx / base, largestPx / base)
    }

    /** 指の間の点(画面の座標)が同じマスの上に残るように拡大縮小する */
    private fun setZoom(newZoom: Float, focus: Offset) {
        if (newZoom == zoom) return
        val oldPitch = pitch
        val boardX = (offsetX + focus.x - padding) / oldPitch
        val boardY = (offsetY + focus.y - padding) / oldPitch
        zoom = newZoom
        val newPitch = pitch
        offsetX = padding + boardX * newPitch - focus.x
        offsetY = padding + boardY * newPitch - focus.y
        clampOffsets()
    }

    // ピンチ(100% を通るときに一瞬止まる)
    private var pinchStartZoom = 1f
    private var pinchReferenceScale = 1f
    private var pinchRawScale = 1f
    /** 100% で止まっている間は、止まった瞬間の指の開き具合を持つ */
    private var holdScale: Float? = null

    /** 二本指で拡大縮小している間か(大きさが毎回変わるので、描いた盤面を取っておかない) */
    var pinching by mutableStateOf(false)
        private set

    fun endPinch() {
        pinching = false
    }

    fun beginPinch() {
        pinching = true
        pinchStartZoom = zoom
        pinchReferenceScale = 1f
        pinchRawScale = 1f
        holdScale = null
    }

    /** ピンチの 1 ステップ。100% で止まった瞬間だけ true を返す */
    fun pinchBy(zoomChange: Float, focus: Offset): Boolean {
        pinchRawScale *= zoomChange
        val raw = pinchRawScale
        var snapped = false
        val hold = holdScale
        val newZoom: Float
        if (hold != null) {
            // 100% で止まっている:指を一定以上動かすまでは 100% のまま
            if (abs(ln(raw / hold)) >= HOLD_THRESHOLD) {
                // 抜け出す:ここから測り直すので、拡大率は 100% から途切れずに続く
                holdScale = null
                pinchStartZoom = 1f
                pinchReferenceScale = raw
            }
            newZoom = 1f
        } else {
            var z = clampZoom(pinchStartZoom * raw / pinchReferenceScale)
            val crossedUp = zoom < 1f && z >= 1f
            val crossedDown = zoom > 1f && z <= 1f
            if (crossedUp || crossedDown) {
                z = 1f
                holdScale = raw
                snapped = true
            }
            newZoom = z
        }
        setZoom(newZoom, focus)
        return snapped
    }

    // 慣性スクロール
    private var flingJob: Job? = null

    fun stopFling() {
        flingJob?.cancel()
        flingJob = null
    }

    fun fling(velocity: Velocity, scope: CoroutineScope, decay: DecayAnimationSpec<Float>) {
        stopFling()
        flingJob = scope.launch {
            launch {
                var last = 0f
                AnimationState(0f, velocity.x).animateDecay(decay) {
                    panBy(value - last, 0f)
                    last = value
                }
            }
            launch {
                var last = 0f
                AnimationState(0f, velocity.y).animateDecay(decay) {
                    panBy(0f, value - last)
                    last = value
                }
            }
        }
    }

    companion object {
        const val SPACING_DP = 2f
        const val PADDING_DP = 8f
        private const val MAX_WINDOW_PX = 4094f
        /** 100% から抜け出すのに必要な指の動き(約 12%) */
        const val HOLD_THRESHOLD = 0.12f
    }
}

@Composable
fun BoardCanvas(
    board: Board,
    boardVersion: Int,
    minimumCellDp: Float,
    longPressSeconds: Float,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    onZoomSnap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // 難易度やマスの大きさの設定が変わったら、表示位置と拡大率は最初(100%)に戻す
    val colors = LocalGameColors.current
    // レトロはマスどうしをすき間なく並べる(区切りは開いたマスの線と立体の縁で見せる)
    val spacingDp = if (colors.isBeveled) 0f else BoardViewport.SPACING_DP
    val viewport = remember(board.rows, board.columns, minimumCellDp, density, spacingDp) {
        BoardViewport(board.rows, board.columns, density, minimumCellDp, spacingDp)
    }
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Float>()
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnSnap by rememberUpdatedState(onZoomSnap)
    val textMeasurer = rememberTextMeasurer()
    val symbols = remember { SymbolCache() }
    val sprites = remember { PixelSprites() }
    val layer = rememberGraphicsLayer()
    val recording = remember(layer) { BoardRecording(layer) }

    // 長押しと判定されるまでの時間を、設定の値にする
    val baseConfiguration = LocalViewConfiguration.current
    val configuration = remember(baseConfiguration, longPressSeconds) {
        object : ViewConfiguration by baseConfiguration {
            override val longPressTimeoutMillis: Long = (longPressSeconds * 1000).toLong()
        }
    }

    CompositionLocalProvider(LocalViewConfiguration provides configuration) {
        Canvas(
            modifier
                .clipToBounds()
                .onSizeChanged { viewport.setViewSize(it.width.toFloat(), it.height.toFloat()) }
                .pointerInput(viewport) {
                    detectTapGestures(
                        onPress = { viewport.stopFling() },
                        onTap = { point -> viewport.cellAt(point)?.let { currentOnTap(it) } },
                        onLongPress = { point -> viewport.cellAt(point)?.let { currentOnLongPress(it) } },
                    )
                }
                .pointerInput(viewport) {
                    panAndZoom(viewport, scope, decay) { currentOnSnap() }
                },
        ) {
            val cell = viewport.cell
            val exact = !viewport.pinching
            val paint: DrawScope.(IntRect) -> Unit = { window ->
                if (colors.isBeveled) drawPixelBoard(board, window, cell, viewport.padding, colors, sprites, density)
                else drawBoard(board, window, cell, viewport.pitch, viewport.padding, colors, symbols, textMeasurer, density, exact)
            }
            if (exact) {
                // 盤面が変わったら(boardVersion)描き直す
                with(recording) { drawRecorded(viewport, RecordingKey(board, boardVersion, cell, colors, density), paint) }
            } else {
                translate(-viewport.offsetX, -viewport.offsetY) { paint(viewport.window()) }
            }
        }
    }
}

/** 一本指でスクロール、二本指で拡大縮小 */
private suspend fun PointerInputScope.panAndZoom(
    viewport: BoardViewport,
    scope: CoroutineScope,
    decay: DecayAnimationSpec<Float>,
    onSnap: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        viewport.stopFling()
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var panning = false
        var pinching = false
        var slop = Offset.Zero
        do {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                if (!pinching) {
                    pinching = true
                    panning = false
                    viewport.beginPinch()
                }
                val zoomChange = event.calculateZoom()
                if (zoomChange != 1f && viewport.pinchBy(zoomChange, event.calculateCentroid(useCurrent = true))) {
                    onSnap()
                }
                // 二本指のときは、タップや長押しにならないように全部の指の動きを使ったことにする
                event.changes.forEach { it.consume() }
            } else if (pressed.size == 1 && !pinching) {
                val change = pressed[0]
                tracker.addPosition(change.uptimeMillis, change.position)
                val delta = change.positionChange()
                if (!panning) {
                    slop += delta
                    if (slop.getDistance() > viewConfiguration.touchSlop) panning = true
                }
                if (panning) {
                    viewport.panBy(delta.x, delta.y)
                    change.consume()
                }
            }
        } while (event.changes.any { it.pressed })
        if (pinching) viewport.endPinch()

        if (panning && !pinching) {
            viewport.fling(tracker.calculateVelocity(), scope, decay)
        }
    }
}

/** 描いて取っておいた盤面が、まだ使えるかどうかを決めるもの */
private data class RecordingKey(
    val board: Board,
    val boardVersion: Int,
    val cell: Float,
    val colors: GameColors,
    val density: Density,
)

/**
 * 描いた盤面を 1 枚の画像として取っておき、スクロール中は位置をずらすだけにする。
 * Ultra の盤面全体は大きすぎるので、見えている範囲に余白を足した分だけを持つ。
 * 盤面・テーマ・マスの大きさが変わったときと、余白の外までスクロールしたときだけ描き直す
 */
private class BoardRecording(private val layer: GraphicsLayer) {
    private var key: RecordingKey? = null
    private var window = IntRect.Zero

    fun DrawScope.drawRecorded(viewport: BoardViewport, newKey: RecordingKey, paint: DrawScope.(IntRect) -> Unit) {
        val visible = viewport.window()
        if (visible.isEmpty) return
        if (key != newKey || !window.contains(visible)) {
            val area = viewport.window(MARGIN)
            key = newKey
            window = area
            layer.compositingStrategy = CompositingStrategy.Offscreen
            layer.record(area.size) {
                translate(-area.left.toFloat(), -area.top.toFloat()) { paint(area) }
            }
        }
        // 画素の位置にそろえて、ずらしてもぼやけないようにする
        translate(
            (window.left - viewport.offsetX).roundToInt().toFloat(),
            (window.top - viewport.offsetY).roundToInt().toFloat(),
        ) { drawLayer(layer) }
    }

    private fun IntRect.contains(other: IntRect) =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private companion object {
        /** 上下左右に足す余白(画面の大きさに対する割合)。持つ画像は最大で画面の 2.25 倍 */
        const val MARGIN = 0.25f
    }
}

/**
 * 数字の文字は、マスの大きさや色が変わったときだけ作り直す。
 * ピンチ中は大きさが毎回変わるので、近い大きさのものを拡大・縮小して使い回し、指を離したら作り直す
 */
internal class SymbolCache {
    private var cellPx = -1f
    private var colorsKey: GameColors? = null
    var numbers: List<TextLayoutResult> = emptyList()
        private set
    /** 数字を描くときの拡大率 */
    var numberScale = 1f
        private set

    fun prepare(cell: Float, colors: GameColors, exact: Boolean, measure: () -> List<TextLayoutResult>) {
        val usable = colors == colorsKey && if (exact) cell == cellPx else cell / cellPx in REUSABLE
        if (!usable) {
            cellPx = cell
            colorsKey = colors
            numbers = measure()
        }
        numberScale = cell / cellPx
    }

    private companion object {
        /** 拡大・縮小しても粗さが目立たない範囲 */
        val REUSABLE = 0.75f..1.34f
    }
}

/** モダンの 1〜8 の数字の文字(光る太字)。レトロの数字はドット絵(PixelArt.kt) */
internal fun measureNumbers(colors: GameColors, fontSize: TextUnit, measurer: TextMeasurer, glowRadius: Float): List<TextLayoutResult> =
    (1..8).map { n ->
        val color = colors.numbers[n - 1]
        measurer.measure(
            "$n",
            TextStyle(
                color = color,
                fontSize = fontSize,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.SansSerif,
                shadow = if (colors.glow) Shadow(color.copy(alpha = 0.85f), blurRadius = glowRadius) else null,
            ),
        )
    }

/** モダンの隠れたマスの縁取り:太く薄い線の上に細く明るい線を重ねて、ネオンのように光らせる */
internal fun DrawScope.drawNeonEdges(colors: GameColors, cell: Float, outline: Path) {
    drawPath(outline, colors.hiddenBorder.copy(alpha = 0.22f), style = Stroke(width = cell * 0.14f))
    drawPath(outline, colors.hiddenBorder.copy(alpha = 0.9f), style = Stroke(width = max(cell * 0.045f, 1f)))
}

/** 盤面のうち window(盤面の座標)にかかるマスを順にたどる */
internal inline fun forEachCell(board: Board, window: IntRect, pitch: Float, padding: Float, action: (index: Int, left: Float, top: Float) -> Unit) {
    val firstColumn = max(floor((window.left - padding) / pitch).toInt(), 0)
    val lastColumn = min(floor((window.right - padding) / pitch).toInt(), board.columns - 1)
    val firstRow = max(floor((window.top - padding) / pitch).toInt(), 0)
    val lastRow = min(floor((window.bottom - padding) / pitch).toInt(), board.rows - 1)
    for (row in firstRow..lastRow) {
        for (column in firstColumn..lastColumn) {
            action(row * board.columns + column, padding + column * pitch, padding + row * pitch)
        }
    }
}

/** モダンの盤面。window にかかるマスだけを、同じ色ごとにまとめて塗る */
private fun DrawScope.drawBoard(
    board: Board,
    window: IntRect,
    cell: Float,
    pitch: Float,
    padding: Float,
    colors: GameColors,
    symbols: SymbolCache,
    measurer: TextMeasurer,
    density: Density,
    exact: Boolean,
) {
    // 縮小してマスがとても小さいときは、数字や記号を省いて色だけで描く(軽さ優先)
    val showSymbols = cell >= 9f * density.density
    if (showSymbols) {
        symbols.prepare(cell, colors, exact) {
            measureNumbers(colors, with(density) { (cell * 0.6f).toSp() }, measurer, cell * 0.25f)
        }
    }

    val radius = CornerRadius(cell * colors.cornerRatio)
    val hidden = Path()
    val revealed = Path()
    var exploded: Path? = null
    forEachCell(board, window, pitch, padding) { index, left, top ->
        val shape = RoundRect(left, top, left + cell, top + cell, radius)
        val face = board.face(index)
        when {
            face.isClosed -> hidden.addRoundRect(shape)
            face == CellFace.EXPLODED -> exploded = Path().apply { addRoundRect(shape) }
            else -> revealed.addRoundRect(shape)
        }
    }
    drawPath(revealed, colors.revealedCell)
    drawPath(revealed, colors.revealedBorder, style = Stroke(width = max(1f, cell * 0.03f)))
    drawPath(hidden, colors.hiddenCell)
    drawNeonEdges(colors, cell, hidden)
    exploded?.let {
        drawPath(it, colors.exploded)
        drawPath(it, colors.exploded.copy(alpha = 0.5f), style = Stroke(width = cell * 0.12f))
    }
    if (!showSymbols) return

    // 数字と記号は、マスの色の上に重ねる
    forEachCell(board, window, pitch, padding) { index, left, top ->
        val face = board.face(index)
        if (!face.isPlain) {
            drawCellSymbol(face, Rect(left, top, left + cell, top + cell), colors, symbols.numbers, symbols.numberScale)
        }
    }
}

/** モダンのマスの中身(数字・旗・地雷・間違った旗の×)を描く。読み上げ用の盤面でも使う */
internal fun DrawScope.drawCellSymbol(
    face: CellFace,
    rect: Rect,
    colors: GameColors,
    numbers: List<TextLayoutResult>,
    numberScale: Float = 1f,
) {
    when (face) {
        CellFace.HIDDEN, CellFace.BLANK -> Unit
        CellFace.FLAG -> drawFlag(rect, colors.flag)
        CellFace.WRONG_FLAG -> drawCross(rect, colors.wrongFlag)
        CellFace.MINE -> drawMine(rect, colors.mine)
        CellFace.EXPLODED -> drawMine(rect, colors.mineOnExploded)
        else -> {
            val layout = numbers[face.number - 1]
            scale(numberScale, pivot = rect.center) {
                drawText(
                    layout,
                    topLeft = Offset(rect.center.x - layout.size.width / 2f, rect.center.y - layout.size.height / 2f),
                )
            }
        }
    }
}

private fun DrawScope.drawFlag(rect: Rect, color: Color) {
    val w = rect.width
    val poleX = rect.left + w * 0.4f
    val top = rect.top + w * 0.22f
    val bottom = rect.bottom - w * 0.22f
    drawLine(color, Offset(poleX, top), Offset(poleX, bottom), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
    val banner = Path().apply {
        moveTo(poleX, top)
        lineTo(rect.left + w * 0.76f, top + w * 0.15f)
        lineTo(poleX, top + w * 0.3f)
        close()
    }
    drawPath(banner, color)
    drawLine(color, Offset(rect.left + w * 0.3f, bottom), Offset(rect.left + w * 0.62f, bottom), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
}

private fun DrawScope.drawMine(rect: Rect, color: Color) {
    val w = rect.width
    val c = rect.center
    val spike = w * 0.3f
    val diagonal = spike * 0.7071f
    val stroke = w * 0.07f
    drawLine(color, Offset(c.x - spike, c.y), Offset(c.x + spike, c.y), stroke, StrokeCap.Round)
    drawLine(color, Offset(c.x, c.y - spike), Offset(c.x, c.y + spike), stroke, StrokeCap.Round)
    drawLine(color, Offset(c.x - diagonal, c.y - diagonal), Offset(c.x + diagonal, c.y + diagonal), stroke, StrokeCap.Round)
    drawLine(color, Offset(c.x - diagonal, c.y + diagonal), Offset(c.x + diagonal, c.y - diagonal), stroke, StrokeCap.Round)
    drawCircle(color, radius = w * 0.2f, center = c)
}

private fun DrawScope.drawCross(rect: Rect, color: Color) {
    val w = rect.width
    val a = w * 0.28f
    val stroke = w * 0.1f
    drawLine(color, Offset(rect.left + a, rect.top + a), Offset(rect.right - a, rect.bottom - a), stroke, StrokeCap.Round)
    drawLine(color, Offset(rect.left + a, rect.bottom - a), Offset(rect.right - a, rect.top + a), stroke, StrokeCap.Round)
}
