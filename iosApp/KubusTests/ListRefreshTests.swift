import KubusShared
import XCTest

final class ListRefreshTests: XCTestCase {
    private enum ReadError: Error { case offline }

    @MainActor
    func testFailurePreservesPreviousListAndAnEmptySuccessClearsIt() async {
        let refresh = ListRefresh()
        var rows = ["cached"]
        let failed: [String]? = await refresh.load { throw ReadError.offline }
        if let failed { rows = failed }
        XCTAssertTrue(refresh.failed)
        XCTAssertEqual(rows, ["cached"])

        let retry: [String]? = await refresh.load { [] }
        if let retry { rows = retry }
        XCTAssertFalse(refresh.failed)
        XCTAssertFalse(refresh.isLoading)
        XCTAssertTrue(rows.isEmpty)
    }

    @MainActor
    func testOutdatedRequestAndAccountChangeCannotPublish() async {
        let refresh = ListRefresh()
        let stale = await refresh.load {
            let newest = await refresh.load { "new" }
            XCTAssertEqual(newest, "new")
            return "old"
        }
        XCTAssertNil(stale)
        let oldAccount = await refresh.load {
            refresh.reset()
            return "previous account"
        }
        XCTAssertNil(oldAccount)
        XCTAssertFalse(refresh.isLoading)
        XCTAssertFalse(refresh.failed)
    }

    func testActivityGroupsOriginalPositionsAndComputesStreaks() async throws {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        let yesterday = try XCTUnwrap(calendar.date(byAdding: .day, value: -1, to: today))
        let times = [today, yesterday, today].map { Int64($0.timeIntervalSince1970 * 1000) }
        let stats = await ActivityStats.calculate(times)
        XCTAssertEqual(stats.days[today], [0, 2])
        XCTAssertEqual(stats.days[yesterday], [1])
        XCTAssertEqual(stats.dailyStreak, 2)
        XCTAssertEqual(stats.currentStreak, 2)
    }

    func testPermissionAndConflictMessagesKeepDiagnosticCodes() {
        XCTAssertTrue(IosAppStrings.shared.memoEditForbidden.contains("403"))
        XCTAssertTrue(IosAppStrings.shared.memoChanged.contains("409"))
    }
}
