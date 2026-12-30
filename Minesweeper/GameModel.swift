import SwiftUI
import UIKit

/// 経過時間。1 秒ごとに変わるので GameModel とは分けて、タイマーの表示だけが更新されるようにする
@MainActor
final class GameClock: ObservableObject {
    @Published private(set) var seconds = 0
    private var task: Task<Void, Never>?

    func start() {
        task?.cancel()
        task = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard !Task.isCancelled, let self else { return }
                self.tick()
            }
        }
    }

    func tick() {
        if seconds < 99_999 { seconds += 1 }
    }

    func stop() {
        task?.cancel()
        task = nil
    }

    func reset() {
        stop()
        seconds = 0
    }
}

@MainActor
final class GameModel: ObservableObject {
    @Published private(set) var board: Board
    let clock = GameClock()
    @Published private(set) var isNewRecord = false
    @Published var flagMode = false
    /// 終わったあと、結果の枠を出しているか(false の間は枠を閉じて盤面を眺められる)
    @Published var showsResult = true
    /// 盤面コードから再現したゲームか(配置が分かっているので、ベスト記録には数えない)
    @Published private(set) var isReplay = false
    @Published var difficulty: Difficulty {
        didSet {
            UserDefaults.standard.set(difficulty.rawValue, forKey: "difficulty")
            newGame()
        }
    }

    init() {
        let saved = UserDefaults.standard.string(forKey: "difficulty")
        let diff = saved.flatMap(Difficulty.init(rawValue:)) ?? .veryEasy
        difficulty = diff
        board = Board(rows: diff.rows, columns: diff.columns, mines: diff.mines)
    }

    var status: GameStatus { board.status }
    /// 経過時間(秒)。刻々と変わる値を画面に出すときは clock を見る
    var elapsed: Int { clock.seconds }
    var isFinished: Bool { status == .won || status == .lost }

    func bestTime(for difficulty: Difficulty) -> Int? {
        let value = UserDefaults.standard.integer(forKey: "best_\(difficulty.rawValue)")
        return value > 0 ? value : nil
    }

    func newGame() {
        startBoard(seed: .freshSeed())
    }

    private func startBoard(seed: UInt64) {
        clock.reset()
        isNewRecord = false
        isReplay = false
        flagMode = false
        showsResult = true
        board = Board(rows: difficulty.rows, columns: difficulty.columns, mines: difficulty.mines, seed: seed)
    }

    /// 今のゲームの盤面コード(最初のマスを開いたあとだけ)
    var boardCode: String? {
        guard let first = board.firstIndex else { return nil }
        return BoardCode(difficulty: difficulty, seed: board.seed, firstIndex: first).text
    }

    /// 盤面コードの配置で遊ぶ。最初のマスが入っていれば、そこを自動で開いて同じ盤面にする。
    /// 読み取れない・盤面の外のマスを指しているときは false
    func play(code: BoardCode) -> Bool {
        let target = code.difficulty ?? difficulty
        var firstIndex: Int?
        if let row = code.firstRow, let column = code.firstColumn {
            guard row < target.rows, column < target.columns else { return false }
            firstIndex = row * target.columns + column
        }
        if difficulty != target {
            difficulty = target
        }
        startBoard(seed: code.seed)
        isReplay = true
        if let firstIndex {
            open(firstIndex)
        }
        return true
    }

    /// 通常タップ:旗モードなら旗、そうでなければ開く
    func tap(_ index: Int) {
        if flagMode && board.cells[index].state != .revealed {
            flag(index)
        } else {
            open(index)
        }
    }

    /// 長押し:旗モードと逆の操作
    func longPress(_ index: Int) {
        if flagMode {
            open(index)
        } else {
            flag(index)
        }
    }

    private func open(_ index: Int) {
        let before = board.status
        guard board.reveal(index) else { return }
        if before == .ready && board.status == .playing { clock.start() }
        handleStatusChange()
        if board.status == .playing {
            Haptics.open()
        }
    }

    private func flag(_ index: Int) {
        guard board.toggleFlag(index) else { return }
        Haptics.flag()
    }

    private func handleStatusChange() {
        switch board.status {
        case .won:
            clock.stop()
            Haptics.result(won: true)
            let key = "best_\(difficulty.rawValue)"
            let best = UserDefaults.standard.integer(forKey: key)
            if !isReplay && (best == 0 || elapsed < best) {
                UserDefaults.standard.set(max(elapsed, 1), forKey: key)
                isNewRecord = true
            }
        case .lost:
            clock.stop()
            Haptics.result(won: false)
        default:
            break
        }
    }
}
