import Foundation

struct ActivityStats: Sendable {
    let days: [Date: [Int]]
    let monthly: [Int]
    let dailyStreak: Int
    let weeklyStreak: Int
    let currentStreak: Int

    @concurrent
    static func calculate(_ timestamps: [Int64]) async -> ActivityStats {
        ActivityStats(timestamps)
    }

    init(_ timestamps: [Int64]) {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        let groups = Dictionary(grouping: timestamps.indices) {
            calendar.startOfDay(for: Date(timeIntervalSince1970: Double(timestamps[$0]) / 1000))
        }
        days = groups
        var counts = Array(repeating: 0, count: 12)
        for (day, entries) in groups where calendar.isDate(day, equalTo: today, toGranularity: .year) {
            let month = calendar.component(.month, from: day)
            if month <= counts.count { counts[month - 1] += entries.count }
        }
        monthly = counts
        let dates = groups.keys.sorted()
        let weeks = Set(dates.compactMap { calendar.dateInterval(of: .weekOfYear, for: $0)?.start })
        func streak(_ starts: [Date], step: Calendar.Component) -> (longest: Int, last: Int) {
            var longest = 0
            var run = 0
            var previous: Date?
            for start in starts {
                let next = previous.flatMap { calendar.date(byAdding: step, value: 1, to: $0) }
                run = start == next ? run + 1 : 1
                longest = max(longest, run)
                previous = start
            }
            return (longest, run)
        }
        let daily = streak(dates, step: .day)
        dailyStreak = daily.longest
        weeklyStreak = streak(weeks.sorted(), step: .weekOfYear).longest
        currentStreak = dates.last.map { calendar.isDateInToday($0) || calendar.isDateInYesterday($0) } == true
            ? daily.last : 0
    }
}
