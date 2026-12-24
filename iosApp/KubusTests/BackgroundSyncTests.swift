import XCTest

final class BackgroundSyncTests: XCTestCase {
    private typealias Conditions = BackgroundSync.Conditions
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func plan(_ conditions: Conditions) -> BackgroundSync.Plan {
        BackgroundSync.plan(for: conditions, now: now)
    }

    func testSystemSavingModesStopTheSync() {
        XCTAssertEqual(plan(Conditions()), .everything)
        XCTAssertEqual(plan(Conditions(online: false)), .skip)
        XCTAssertEqual(plan(Conditions(lowData: true)), .skip)
        XCTAssertEqual(plan(Conditions(lowPower: true)), .skip)
        XCTAssertEqual(plan(Conditions(hot: true)), .skip)
    }

    func testAttachmentsWaitForAnUnmeteredNetworkAndAnUnlockedDevice() {
        XCTAssertEqual(plan(Conditions(metered: true)), .textOnly)
        XCTAssertEqual(plan(Conditions(locked: true)), .textOnly)
    }

    func testRecentSyncsAreNotRepeated() {
        func ago(_ minutes: Double) -> Date { now - minutes * 60 }
        XCTAssertEqual(plan(Conditions(lastSynced: ago(10))), .skip)
        XCTAssertEqual(plan(Conditions(lastSynced: ago(20))), .everything)
        XCTAssertEqual(plan(Conditions(metered: true, lastSynced: ago(60))), .skip)
        XCTAssertEqual(plan(Conditions(metered: true, lastSynced: ago(121))), .textOnly)
        // The clock was set back.
        XCTAssertEqual(plan(Conditions(lastSynced: ago(-600))), .everything)
    }

    func testUnreachableServersAreTriedLessOften() {
        XCTAssertEqual([0, 1, 2, 4, 50].map { BackgroundSync.delay(afterFailures: $0) / 3600 }, [0.5, 1, 2, 8, 8])
    }
}
