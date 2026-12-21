import SwiftUI
import UIKit
import KubusShared

extension SpaceFeedItem {
    var hasConflict: Bool {
        if case .other(let memo) = self { return memo.hasConflict }
        return false
    }

    var spaceName: String {
        switch self {
        case .own(let memo): memo.space ?? ""
        case .other(let memo): memo.space
        }
    }

    var content: String {
        switch self {
        case .own(let memo): memo.content
        case .other(let memo): memo.content
        }
    }

    var exportText: String {
        "\(formatTimestamp(epochMillis))\n\(content)"
    }
}

struct MemosFeedView: View {
    private enum Order { case pinned, newest, oldest }

    @Environment(\.colorScheme) private var colorScheme
    let store: KubusAppStore
    @State private var menu = MemoMenuState()
    @State private var openedMemo: SpaceFeedItem?
    @State private var composing = false
    @State private var order: Order = .pinned
    @State private var selecting = false
    @State private var selection = Set<String>()

    private var items: [SpaceFeedItem] {
        let feed = store.selectedSpace.map { store.filteredSpaceFeedItems(for: $0) }
            ?? store.filteredPersonalMemos.map(SpaceFeedItem.own)
        switch order {
        case .pinned: return feed
        case .newest: return feed.sorted { $0.epochMillis > $1.epochMillis }
        case .oldest: return feed.sorted { $0.epochMillis < $1.epochMillis }
        }
    }

    var body: some View {
        let feed = items
        ScrollView {
            LazyVStack(alignment: .leading, spacing: KubusSpacing.lg) {
                HStack {
                    Text("\(feed.count) Memos").foregroundStyle(.secondary)
                    if let tag = store.effectiveSelectedTag {
                        Button { store.selectedTag = nil } label: {
                            Label("#\(tag)", systemImage: "xmark.circle.fill")
                        }
                    }
                    Spacer()
                    if store.syncStatus.unsyncedCount > 0 {
                        KubusStatusBadge(
                            text: String(localized: "\(Int(store.syncStatus.unsyncedCount)) PENDING"),
                            background: KubusColors.neonLime,
                            foreground: KubusColors.onNeonLime
                        )
                    }
                }
                .font(.subheadline)
                if let message = store.errorBanner { errorCard(message) }
                if feed.isEmpty {
                    ContentUnavailableView("No Notes Yet", systemImage: "note.text",
                        description: Text("Tap New Memo to capture your first note."))
                }
                ForEach(feed) { item in
                    if selecting {
                        Button {
                            if !selection.insert(item.id).inserted { selection.remove(item.id) }
                        } label: {
                            HStack {
                                Image(systemName: selection.contains(item.id) ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(KubusColors.adaptivePrimary)
                                card(item).allowsHitTesting(false)
                            }
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(selection.contains(item.id) ? .isSelected : [])
                    } else {
                        row(item)
                    }
                }
            }
            .padding(.horizontal, KubusSpacing.lg)
            .padding(.bottom, 96)
        }
        .background(KubusColors.canvas(for: colorScheme))
        .refreshable { await store.sync() }
        .navigationTitle(store.selectedSpace?.title ?? String(localized: "Personal"))
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if selecting {
                    Button("Done") {
                        selection.removeAll()
                        selecting = false
                    }
                } else {
                    NavigationLink {
                        SearchView(store: store)
                    } label: {
                        Label("Search", systemImage: "magnifyingglass")
                    }
                    feedMenu(feed)
                }
            }
            if selecting {
                ToolbarItemGroup(placement: .bottomBar) {
                    let chosen = feed.filter { selection.contains($0.id) }
                    Button("Select All") { selection = Set(feed.map(\.id)) }
                    Spacer()
                    MemoExportButtons(entries: chosen, export: $menu.export)
                        .disabled(chosen.isEmpty)
                }
            }
        }
        .overlay {
            if !selecting {
                GeometryReader { bounds in
                    // Measure from the screen edge, including the home indicator inset only once.
                    let margin: CGFloat = 27
                    Button { composing = true } label: {
                        Image(systemName: "plus")
                            .font(.title2.weight(.medium))
                            .frame(width: 50, height: 50)
                            .foregroundStyle(KubusColors.onNeonLime)
                    }
                    .buttonStyle(.plain)
                    .glassEffect(.regular.tint(KubusColors.neonLime).interactive(), in: .circle)
                    .accessibilityLabel("New Memo")
                    .padding(.trailing, margin)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .offset(y: min(bounds.safeAreaInsets.bottom, 34) - margin)
                }
            }
        }
        .navigationDestination(item: $openedMemo) { MemoDetailView(store: store, original: $0) }
        .sheet(isPresented: $composing) { MemoEditorSheet(store: store, editingMemo: nil) }
        .memoPresentations(store: store, state: $menu)
    }

    private func feedMenu(_ feed: [SpaceFeedItem]) -> some View {
        Menu {
            Menu {
                Picker("Sort By", selection: $order) {
                    Text("Pinned First").tag(Order.pinned)
                    Text("Newest First").tag(Order.newest)
                    Text("Oldest First").tag(Order.oldest)
                }
            } label: { Label("Sort By", systemImage: "arrow.up.arrow.down") }
            Button("Select Memos", systemImage: "checkmark.circle") { selecting = true }
                .disabled(feed.isEmpty)
            let tags = store.activeFeedTags
            if !tags.isEmpty {
                Menu {
                    Picker("Tags", selection: Binding(get: { store.effectiveSelectedTag }, set: { store.selectedTag = $0 })) {
                        Text("All").tag(nil as String?)
                        ForEach(tags, id: \.self) { tag in Text("#\(tag)").tag(Optional(tag)) }
                    }
                } label: { Label("Tags", systemImage: "tag") }
            }
            Divider()
            MemoExportButtons(entries: feed, export: $menu.export).disabled(feed.isEmpty)
        } label: {
            Label("More", systemImage: "ellipsis")
        }
    }

    @ViewBuilder
    private func row(_ item: SpaceFeedItem) -> some View {
        card(item)
            .contentShape(Rectangle())
            .onTapGesture { openedMemo = item }
            .accessibilityAction(named: Text("Open Memo")) { openedMemo = item }
            .overlay(alignment: .bottomTrailing) {
                Menu { MemoMenuItems(store: store, item: item, state: $menu) } label: {
                    Image(systemName: "ellipsis").frame(width: 48, height: 44)
                }
                .foregroundStyle(.secondary)
                .accessibilityLabel("More")
            }
            .contextMenu { MemoMenuItems(store: store, item: item, state: $menu) }
    }

    private func card(_ item: SpaceFeedItem) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            switch item {
            case .own(let memo):
                PersonalMemoCard(memo: memo, store: store,
                    accessToken: store.activeAccessToken, activeHost: store.activeHost)
            case .other(let entity):
                SpaceMemoCard(entity: entity, store: store,
                    accessToken: store.activeAccessToken, activeHost: store.activeHost,
                    onResolveConflict: entity.hasConflict && store.capabilities(for: item)?.canEdit == true ? { menu.editing = item } : nil)
            }
            Divider()
            Text(formatTimestamp(item.epochMillis))
                .font(.caption)
                .foregroundStyle(.secondary)
                .padding(.leading, KubusSpacing.lg)
                .padding(.trailing, 48)
                .frame(minHeight: 44)
        }
        .background(KubusColors.cardSurface(for: colorScheme))
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.lg))
    }

    private func errorCard(_ message: String) -> some View {
        HStack(spacing: KubusSpacing.sm) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(KubusColors.error(for: colorScheme))
            Text(message)
                .font(.footnote)
                .foregroundStyle(KubusColors.ink(for: colorScheme))
            Spacer()
            Button {
                store.errorBanner = nil
            } label: {
                Image(systemName: "xmark")
                    .font(.caption)
            }
        }
        .padding(KubusSpacing.md)
        .background(KubusColors.cardSurface(for: colorScheme))
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
    }
}

private struct PersonalMemoCard: View {
    @Environment(\.colorScheme) private var colorScheme
    let memo: MemoEntity
    let store: KubusAppStore
    let accessToken: String?
    let activeHost: String?

    var body: some View {
        VStack(alignment: .leading, spacing: KubusSpacing.sm) {
            HStack(spacing: KubusSpacing.sm) {

                if memo.pinned { MemoPinnedBadge() }

                if memo.needsSync {
                    KubusStatusBadge(
                        text: String(localized: "LOCAL"),
                        background: KubusColors.neonLime,
                        foreground: KubusColors.onNeonLime
                    )
                }

                Spacer()

                Text(memo.visibility.name)
                    .font(.system(.caption2, design: .monospaced))
                    .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
            }

            SavedMemoMarkdown(store: store, item: .own(memo), preview: true)

            let attachments = memo.resources.map(KubusAttachmentItem.init)
            if !attachments.isEmpty {
                MemoAttachmentsView(
                    items: attachments,
                    accessToken: accessToken,
                    activeHost: activeHost
                )
            }

            if let loc = memo.location {
                HStack(spacing: 4) {
                    Image(systemName: "mappin.and.ellipse")
                    Text(loc.placeholder.isEmpty ? "\(loc.latitude), \(loc.longitude)" : loc.placeholder)
                }
                .font(.system(.caption, design: .monospaced))
                .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
            }
        }
        .padding(KubusSpacing.lg)
        .frame(maxWidth: .infinity, alignment: .leading)

    }
}

private struct SpaceMemoCard: View {
    @Environment(\.colorScheme) private var colorScheme
    let entity: SpaceMemoEntity
    let store: KubusAppStore
    let accessToken: String?
    let activeHost: String?
    let onResolveConflict: (() -> Void)?

    var body: some View {
        VStack(alignment: .leading, spacing: KubusSpacing.sm) {
            HStack(spacing: KubusSpacing.sm) {
                if entity.pinned { MemoPinnedBadge() }
                if let author = entity.creatorName, !author.isEmpty {
                    Text(author)
                        .font(.system(.caption, design: .monospaced, weight: .bold))
                        .foregroundStyle(KubusColors.primary(for: colorScheme))
                }
                Spacer()
                if entity.hasConflict, let onResolveConflict {
                    Button("Resolve", action: onResolveConflict)
                        .font(.system(.caption2, design: .monospaced, weight: .bold))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(KubusColors.error(for: colorScheme))
                        .foregroundStyle(KubusColors.onError(for: colorScheme))
                        .clipShape(Capsule())
                } else if entity.needsSync {
                    KubusStatusBadge(text: String(localized: "PENDING"),
                        background: KubusColors.neonLime, foreground: KubusColors.onNeonLime)
                }
            }

            SavedMemoMarkdown(store: store, item: .other(entity), preview: true)

            let attachments = entity.parsedResources.map(KubusAttachmentItem.init)
            if !attachments.isEmpty {
                MemoAttachmentsView(
                    items: attachments,
                    accessToken: accessToken,
                    activeHost: activeHost
                )
            }
        }
        .padding(KubusSpacing.lg)
        .frame(maxWidth: .infinity, alignment: .leading)

    }
}

extension MemoEntity: @retroactive Identifiable {
    public var id: String { identifier }
}

extension SpaceMemoEntity: @retroactive Identifiable {
    public var id: String { remoteId }
}

func formatTimestamp(_ epochMillis: Int64) -> String {
    let date = Date(timeIntervalSince1970: TimeInterval(epochMillis) / 1000.0)
    return date.formatted(date: .abbreviated, time: .shortened)
}
