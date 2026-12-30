import Combine
import XCTest
@testable import Minesweeper

/// 無駄な描き直しをしていないか、描き直しを省いても正しい絵になっているかを確かめるテスト
@MainActor
final class RedrawTests: XCTestCase {
    private func makeView(_ theme: AppTheme) -> BoardScrollView {
        let ultra = Difficulty.ultra
        var board = Board(rows: ultra.rows, columns: ultra.columns, mines: ultra.mines, seed: 5)
        board.reveal(2080)
        for i in stride(from: 0, to: board.cells.count, by: 3) where !board.cells[i].isMine { board.reveal(i) }
        for i in stride(from: 0, to: board.cells.count, by: 7) where board.cells[i].state == .hidden { board.toggleFlag(i) }
        let view = BoardScrollView(frame: CGRect(x: 0, y: 0, width: 393, height: 600))
        view.showsVerticalScrollIndicator = false
        view.showsHorizontalScrollIndicator = false
        view.setTheme(theme)
        view.update(board: board, minimumCellSize: 0)
        display(view)
        return view
    }

    /// 画面の更新 1 回分(配置と、必要なら描画)
    private func display(_ view: BoardScrollView) {
        view.layoutIfNeeded()
        view.canvas.layer.displayIfNeeded()
    }

    /// 今見えている絵の画素。縮小の誤差が混ざらないよう、描いたときと同じ細かさで取り出す
    private func pixels(_ view: BoardScrollView) -> [UInt8] {
        let scale = view.canvas.contentScaleFactor
        let width = Int(view.bounds.width * scale), height = Int(view.bounds.height * scale)
        var data = [UInt8](repeating: 0, count: width * height * 4)
        data.withUnsafeMutableBytes { buffer in
            let context = CGContext(data: buffer.baseAddress, width: width, height: height, bitsPerComponent: 8,
                                    bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
                                    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
            context.scaleBy(x: scale, y: scale)
            context.translateBy(x: -view.bounds.minX, y: -view.bounds.minY)
            view.layer.render(in: context)
        }
        return data
    }

    func testScrollingRedrawsOnlyWhenLeavingTheMargin() {
        for theme in AppTheme.allCases {
            let view = makeView(theme)
            view.contentOffset = CGPoint(x: 200, y: 60)
            display(view)
            let before = view.canvas.drawCount
            for _ in 0..<60 {
                view.contentOffset.x += 3
                view.contentOffset.y += 10
                display(view)
                XCTAssertTrue(view.canvas.frame.contains(view.bounds), "\(theme): 描いていない部分が見えている")
            }
            let draws = view.canvas.drawCount - before
            print("REDRAW \(theme) scroll 60 frames: \(draws) draws")
            XCTAssertLessThanOrEqual(draws, 6, "\(theme)")
            XCTAssertGreaterThan(draws, 0, "\(theme)")
        }
    }

    func testScrolledPictureMatchesAFreshOne() {
        for theme in AppTheme.allCases {
            let scrolled = makeView(theme)
            for _ in 0..<50 {
                scrolled.contentOffset.x += 7
                scrolled.contentOffset.y += 13
                display(scrolled)
            }
            let fresh = makeView(theme)
            fresh.contentOffset = scrolled.contentOffset
            fresh.canvas.setNeedsDisplay()
            display(fresh)
            let a = pixels(scrolled), b = pixels(fresh)
            XCTAssertGreaterThan(Set(a.prefix(200_000)).count, 8, "\(theme): 盤面が描かれていない")
            XCTAssertEqual(a.count, b.count)
            if a != b {
                let differences = zip(a, b).map { abs(Int($0) - Int($1)) }.filter { $0 > 2 }
                print("REDRAW \(theme) picture: \(differences.count) of \(a.count) values differ, max \(differences.max() ?? 0)")
                XCTAssertTrue(differences.isEmpty, "\(theme): スクロール後の絵が違う(\(differences.count) か所、最大 \(differences.max() ?? 0))")
            }
        }
    }

    func testPinchingReusesNumberImages() {
        let view = makeView(.modern)
        let before = view.canvas.imageBuildCount
        let focus = CGPoint(x: view.bounds.midX, y: view.bounds.midY)
        view.pinch(.began, scale: 1, at: focus)
        for step in 1...60 {
            view.pinch(.changed, scale: 1 + CGFloat(step) / 30, at: focus)
            display(view)
        }
        let builds = view.canvas.imageBuildCount - before
        print("REDRAW pinch 60 frames: \(builds) image builds")
        XCTAssertLessThanOrEqual(builds, 5)
        // 指を離したら、その大きさでくっきり描き直す
        view.pinch(.ended, scale: 3, at: focus)
        display(view)
        XCTAssertEqual(view.canvas.cachedSize, view.cellSize)
        XCTAssertFalse(view.isPinching)
    }

    func testTimerDoesNotRefreshTheWholeScreen() {
        let game = GameModel()
        var refreshes = 0
        let subscription = game.objectWillChange.sink { refreshes += 1 }
        for _ in 0..<5 { game.clock.tick() }
        XCTAssertEqual(game.elapsed, 5)
        XCTAssertEqual(refreshes, 0)
        subscription.cancel()
    }
}
