import SwiftUI
import KubusShared
import NaturalLanguage
import Charts

private struct ActivityStats {
    let days: [Date: [MemoEntity]]
    let monthly: [Int]
    let dailyStreak: Int
    let weeklyStreak: Int
    let currentStreak: Int

    init(_ memos: [MemoEntity]) {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: .now)
        let groups = Dictionary(grouping: memos) {
            calendar.startOfDay(for: Date(timeIntervalSince1970: Double($0.date.toEpochMilliseconds()) / 1000))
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

private struct WordCount: View {
    let memos: [MemoEntity]
    @State private var total: Int?

    var body: some View {
        Group {
            if let total {
                Text("\(total) Words")
            } else {
                ProgressView().controlSize(.small)
            }
        }
        .task(id: memos) {
            let result = await Self.count(memos.map(\.content))
            if !Task.isCancelled { total = result }
        }
    }

    @concurrent
    private static func count(_ texts: [String]) async -> Int {
        let tokenizer = NLTokenizer(unit: .word)
        var total = 0
        for text in texts {
            if Task.isCancelled { break }
            tokenizer.string = text
            tokenizer.enumerateTokens(in: text.startIndex..<text.endIndex) { _, _ in
                total += 1
                return true
            }
        }
        return total
    }
}

struct InsightsPreview: View {
    let memos: [MemoEntity]

    var body: some View {
        let stats = ActivityStats(memos)
        VStack(alignment: .leading, spacing: 12) {
            Text("Insights").font(.headline)
            HStack(alignment: .bottom, spacing: 24) {
                VStack(alignment: .leading) {
                    Text(stats.monthly.reduce(0, +), format: .number).font(.largeTitle.bold())
                    Text("Memos This Year")
                }
                VStack(alignment: .leading, spacing: 8) {
                    Label("\(stats.days.count) Days", systemImage: "calendar")
                    Label { WordCount(memos: memos) } icon: { Image(systemName: "text.quote") }
                }
            }
            .font(.subheadline)
        }
        .padding(18)
        .frame(maxWidth: .infinity, minHeight: 144, alignment: .leading)
        .foregroundStyle(.white)
        .background(KubusColors.electricCobalt, in: RoundedRectangle(cornerRadius: KubusRadius.lg))
        .accessibilityElement(children: .combine)
    }
}

struct InsightsView: View {
    let store: KubusAppStore
    @State private var month = Date.now
    @State private var selectedDay: Date?
    @State private var openedMemo: SpaceFeedItem?
    private let calendar = Calendar.current

    var body: some View {
        let stats = ActivityStats(store.memos)
        List {
            Section("Streaks") {
                LabeledContent("Current Streak", value: String(localized: "\(stats.currentStreak) Days"))
                LabeledContent("Longest Daily Streak", value: String(localized: "\(stats.dailyStreak) Days"))
                LabeledContent("Longest Weekly Streak", value: String(localized: "\(stats.weeklyStreak) Weeks"))
            }
            Section("Stats") {
                LabeledContent("Memos This Year", value: stats.monthly.reduce(0, +).formatted())
                Chart(stats.monthly.indices, id: \.self) { index in
                    BarMark(x: .value("Month", index + 1), y: .value("Memos", stats.monthly[index]))
                        .foregroundStyle(KubusColors.adaptivePrimary)
                }
                .frame(height: 110)
                LabeledContent("Days With Memos", value: stats.days.count.formatted())
                WordCount(memos: store.memos)
            }
            Section("Calendar") {
                calendarGrid(stats)
                if let day = selectedDay {
                    ForEach(stats.days[day] ?? []) { memo in
                        VStack(alignment: .leading) {
                            Text(day, style: .date).font(.caption).foregroundStyle(.secondary)
                            SavedMemoMarkdown(store: store, item: .own(memo), preview: true)
                        }
                        .contentShape(Rectangle())
                        .onTapGesture { openedMemo = .own(memo) }
                        .accessibilityAction(named: Text("Open Memo")) { openedMemo = .own(memo) }
                    }
                }
            }
        }
        .navigationDestination(item: $openedMemo) { MemoDetailView(store: store, original: $0) }
        .navigationTitle("Insights")
        .navigationBarTitleDisplayMode(.large)
    }

    private func calendarGrid(_ stats: ActivityStats) -> some View {
        let first = calendar.dateInterval(of: .month, for: month)?.start ?? month
        let offset = (calendar.component(.weekday, from: first) - calendar.firstWeekday + 7) % 7
        let count = calendar.range(of: .day, in: .month, for: first)?.count ?? 0
        return VStack {
            HStack {
                Text(month, format: .dateTime.month(.wide).year()).font(.headline)
                Spacer()
                monthButton(-1)
                monthButton(1)
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: 7), spacing: 0) {
                ForEach(0..<7, id: \.self) { i in
                    Text(calendar.veryShortStandaloneWeekdaySymbols[(calendar.firstWeekday - 1 + i) % 7])
                        .font(.caption).foregroundStyle(.secondary)
                }
                ForEach(0..<(count + offset), id: \.self) { i in
                    if i < offset {
                        Color.clear
                    } else if let day = calendar.date(byAdding: .day, value: i - offset, to: first) {
                        let total = stats.days[day]?.count ?? 0
                        Button { selectedDay = day } label: {
                            Text("\(i - offset + 1)")
                                .font(.callout.monospacedDigit())
                                .foregroundStyle(day == selectedDay ? Color.white : Color.primary)
                                .frame(maxWidth: .infinity, minHeight: 44)
                                .background(day == selectedDay ? KubusColors.electricCobalt : .clear, in: Circle())
                                .overlay(alignment: .bottom) {
                                    if total > 0 {
                                        Circle().fill(day == selectedDay ? .white : KubusColors.adaptivePrimary)
                                            .frame(width: 5, height: 5).padding(.bottom, 5)
                                    }
                                }
                        }
                        .disabled(total == 0)
                        .accessibilityLabel(Text(day, style: .date))
                        .accessibilityValue(Text("\(total) Memos"))
                    }
                }
            }
        }
        .buttonStyle(.plain)
    }

    private func monthButton(_ delta: Int) -> some View {
        Button {
            month = calendar.date(byAdding: .month, value: delta, to: month) ?? month
            selectedDay = nil
        } label: {
            Image(systemName: delta < 0 ? "chevron.left" : "chevron.right")
                .frame(width: 44, height: 44)
                .foregroundStyle(KubusColors.adaptivePrimary)
        }
        .accessibilityLabel(delta < 0 ? Text("Previous Month") : Text("Next Month"))
    }
}
