import BackgroundTasks
import Foundation
import Network
import UIKit

/// When the system may sync for us, and how much. iOS picks the moment; these rules only say no.
enum BackgroundSync {
    /// Also listed in Info.plist under BGTaskSchedulerPermittedIdentifiers.
    static let taskIdentifier = "io.github.slopcommunistcooperative.meowmos.ios.refresh"

    enum Plan: Equatable { case skip, textOnly, everything }

    struct Conditions {
        var online = true
        /// Low Data Mode, set per Wi-Fi network or for cellular data.
        var lowData = false
        /// Cellular data or a personal hotspot.
        var metered = false
        var lowPower = false
        var hot = false
        /// Attachments cannot be read while the device is locked.
        var locked = false
        var lastSynced: Date?
    }

    /// Every sync reads the whole memo list, so metered networks get fewer of them.
    static func plan(for conditions: Conditions, now: Date = .now) -> Plan {
        guard conditions.online, !conditions.lowData, !conditions.lowPower, !conditions.hot else { return .skip }
        if let last = conditions.lastSynced, last <= now {
            let minimum: TimeInterval = conditions.metered ? 2 * 3600 : 15 * 60
            guard now.timeIntervalSince(last) >= minimum else { return .skip }
        }
        return conditions.metered || conditions.locked ? .textOnly : .everything
    }

    /// Half an hour, doubling to eight hours while the server cannot be reached.
    static func delay(afterFailures failures: Int) -> TimeInterval {
        30 * 60 * TimeInterval(1 << min(max(failures, 0), 4))
    }

    @MainActor
    static func currentConditions(lastSynced: Date?) async -> Conditions {
        let process = ProcessInfo.processInfo
        var conditions = Conditions(lowPower: process.isLowPowerModeEnabled,
                                    hot: [.serious, .critical].contains(process.thermalState),
                                    locked: !UIApplication.shared.isProtectedDataAvailable,
                                    lastSynced: lastSynced)
        conditions.online = false
        for await path in NWPathMonitor() {
            conditions.online = path.status == .satisfied
            conditions.lowData = path.isConstrained
            conditions.metered = path.isExpensive
            break
        }
        return conditions
    }

    private static let failuresKey = "backgroundSyncFailures"

    static func record(success: Bool) {
        let defaults = UserDefaults.standard
        defaults.set(success ? 0 : defaults.integer(forKey: failuresKey) + 1, forKey: failuresKey)
    }

    /// Replaces any earlier request. Fails harmlessly when Background App Refresh is off.
    static func schedule() {
        let request = BGAppRefreshTaskRequest(identifier: taskIdentifier)
        request.earliestBeginDate = Date.now + delay(afterFailures: UserDefaults.standard.integer(forKey: failuresKey))
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            NSLog("Kubus could not schedule background sync (%ld)", (error as NSError).code)
        }
    }
}

/// Asks for a little more time when the app is left in the middle of a sync.
@MainActor
final class SyncGracePeriod {
    private var task = UIBackgroundTaskIdentifier.invalid

    func begin() {
        guard task == .invalid else { return }
        task = UIApplication.shared.beginBackgroundTask(withName: "Finish sync") { [weak self] in
            self?.end()
        }
    }

    func end() {
        guard task != .invalid else { return }
        UIApplication.shared.endBackgroundTask(task)
        task = .invalid
    }
}
