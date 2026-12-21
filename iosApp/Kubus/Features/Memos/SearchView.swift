import SwiftUI
import UIKit
import KubusShared

private struct MemoSearchField: UIViewControllerRepresentable {
    @Binding var query: String
    @Binding var suggestion: SearchSuggestion?
    let focusRequest: Int

    final class Controller: UIViewController, UISearchTextFieldDelegate {
        let field = UISearchTextField()
        var onChange: ((String, SearchSuggestion?) -> Void)?
        var focusRequest = 0
        private var hasAppeared = false

        override func loadView() {
            field.borderStyle = .none
            field.backgroundColor = .clear
            field.leftView = nil
            field.leftViewMode = .never
            field.clearButtonMode = .never
            field.font = .preferredFont(forTextStyle: .body)
            field.adjustsFontForContentSizeCategory = true
            field.returnKeyType = .search
            field.autocorrectionType = .no
            field.autocapitalizationType = .none
            field.allowsCopyingTokens = false
            field.allowsDeletingTokens = true
            field.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
            field.accessibilityLabel = String(localized: "Search")
            field.accessibilityHint = String(localized: "Search notes and attachments")
            field.delegate = self
            field.addTarget(self, action: #selector(changed), for: .editingChanged)
            view = field
        }

        override func viewDidAppear(_ animated: Bool) {
            super.viewDidAppear(animated)
            guard !hasAppeared else { return }
            hasAppeared = true
            field.becomeFirstResponder()
        }

        override func viewWillDisappear(_ animated: Bool) {
            field.resignFirstResponder()
            super.viewWillDisappear(animated)
        }

        @objc private func changed() {
            guard field.markedTextRange == nil else { return }
            onChange?(field.text ?? "", field.tokens.first?.representedObject as? SearchSuggestion)
        }

        func textFieldShouldReturn(_ textField: UITextField) -> Bool {
            textField.resignFirstResponder()
            return true
        }
    }

    func makeUIViewController(context: Context) -> Controller {
        let controller = Controller()
        controller.onChange = { text, filter in
            query = text
            suggestion = filter
        }
        return controller
    }

    func updateUIViewController(_ controller: Controller, context: Context) {
        let field = controller.field
        let current = field.tokens.first?.representedObject as? SearchSuggestion
        if current != suggestion {
            if let suggestion {
                let token = UISearchToken(icon: UIImage(systemName: suggestion.icon), text: suggestion.title)
                token.representedObject = suggestion
                field.tokens = [token]
            } else {
                field.tokens = []
            }
        }
        field.placeholder = suggestion == nil ? String(localized: "Search") : nil
        if field.markedTextRange == nil && field.text != query { field.text = query }
        if controller.focusRequest != focusRequest {
            controller.focusRequest = focusRequest
            field.becomeFirstResponder()
        }
    }
}

private enum SearchSuggestion: CaseIterable {
    case attachments, text, photos, videos, places, archived

    var title: String {
        switch self {
        case .attachments: String(localized: "Attachments Only")
        case .text: String(localized: "Text Only")
        case .photos: String(localized: "Photos")
        case .videos: String(localized: "Videos")
        case .places: String(localized: "Places")
        case .archived: String(localized: "Archived")
        }
    }

    var icon: String {
        switch self {
        case .attachments: "paperclip"
        case .text: "text.alignleft"
        case .photos: "photo"
        case .videos: "video"
        case .places: "mappin.and.ellipse"
        case .archived: "archivebox"
        }
    }

    var searchesAttachments: Bool {
        switch self {
        case .attachments, .photos, .videos: true
        case .text, .places, .archived: false
        }
    }
}

struct SearchView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let store: KubusAppStore

    @Environment(\.dismiss) private var dismiss
    @State private var focusRequest = 0
    @State private var suggestion: SearchSuggestion?
    @State private var query: String = ""
    @State private var openedMemo: SpaceFeedItem?
    @State private var selectedAttachment: KubusAttachmentItem? = nil

    private var fade: Animation? { reduceMotion ? nil : KubusMotion.supportControl }
    private var showingSuggestions: Bool { trimmedQuery.isEmpty && suggestion == nil }

    private var trimmedQuery: String {
        query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var memoResults: [SpaceFeedItem] {
        if suggestion == .archived {
            let archived = store.archivedMemos.filter {
                trimmedQuery.isEmpty || $0.content.localizedCaseInsensitiveContains(trimmedQuery)
            }
            return archived.map(SpaceFeedItem.own).sorted { $0.epochMillis > $1.epochMillis }
        }
        let ownHits = store.facade.searchMemos(
            active: store.memos,
            archived: store.archivedMemos,
            query: trimmedQuery,
            includeArchived: false
        )
        let ownRemoteIds = Set(store.memos.compactMap { $0.remoteId })
        let otherSpaceCandidates = store.allSpaceMemos.filter { !ownRemoteIds.contains($0.remoteId) }
        let spaceHits: [SpaceMemoEntity]
        if trimmedQuery.isEmpty {
            spaceHits = otherSpaceCandidates
        } else {
            spaceHits = otherSpaceCandidates.filter { entity in
                entity.content.localizedCaseInsensitiveContains(trimmedQuery)
                    || (entity.creatorName?.localizedCaseInsensitiveContains(trimmedQuery) ?? false)
            }
        }

        let combined = ownHits.map(SpaceFeedItem.own) + spaceHits.map(SpaceFeedItem.other)
        return combined.filter { result in
            switch (suggestion, result) {
            case (.text, .own(let memo)): memo.resources.isEmpty && !memo.content.isEmpty
            case (.text, .other(let memo)): memo.parsedResources.isEmpty && !memo.content.isEmpty
            case (.places, .own(let memo)): memo.location != nil
            case (.places, .other(let memo)): memo.location != nil
            default: true
            }
        }.sorted { $0.epochMillis > $1.epochMillis }
    }

    private var attachmentResults: [KubusAttachmentItem] {
        var byId: [String: KubusAttachmentItem] = [:]
        for resource in store.resources {
            let item = KubusAttachmentItem(resource: resource)
            byId[item.id] = item
        }
        for entity in store.allSpaceMemos {
            for resource in entity.parsedResources {
                let item = KubusAttachmentItem(resource: resource)
                if byId[item.id] == nil {
                    byId[item.id] = item
                }
            }
        }
        let allItems = byId.values.filter { item in
            switch suggestion {
            case .photos: item.isImage
            case .videos:
                item.mimeType?.lowercased().hasPrefix("video/") == true ||
                    ["mov", "mp4", "m4v", "webm", "mkv", "avi"].contains((item.filename as NSString).pathExtension.lowercased())
            default: true
            }
        }
        guard !trimmedQuery.isEmpty else {
            return allItems.sorted { $0.filename.localizedStandardCompare($1.filename) == .orderedAscending }
        }
        return allItems.filter { item in
            item.filename.localizedCaseInsensitiveContains(trimmedQuery)
                || (item.mimeType?.localizedCaseInsensitiveContains(trimmedQuery) ?? false)
        }.sorted { $0.filename.localizedStandardCompare($1.filename) == .orderedAscending }
    }

    var body: some View {
        ScrollView {
            ZStack(alignment: .topLeading) {
                if showingSuggestions {
                    suggestions.transition(.opacity)
                } else {
                    results.transition(.opacity)
                }
            }
            .animation(fade, value: showingSuggestions)
        }
        .scrollDismissesKeyboard(.interactively)
        .toolbar(.hidden, for: .navigationBar)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            searchBar
        }
        .background {
            KubusColors.canvas(for: colorScheme).ignoresSafeArea()
        }
        .task {
            await store.loadArchivedMemos()
            await store.loadResources()
        }
        .navigationDestination(item: $openedMemo) { item in
            MemoDetailView(store: store, original: item).toolbar(.visible, for: .navigationBar)
        }
        .fullScreenCover(item: $selectedAttachment) { item in
            AttachmentLightboxView(
                item: item,
                accessToken: store.activeAccessToken,
                activeHost: store.activeHost
            )
        }
    }

    private var suggestions: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Suggested")
                .font(.title3.bold())
                .accessibilityAddTraits(.isHeader)
                .padding(.leading, 4)
                .padding(.bottom, 6)
            ForEach(SearchSuggestion.allCases, id: \.self) { item in
                if item != .attachments { Divider() }
                Button {
                    suggestion = item
                    focusRequest += 1
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: item.icon)
                            .frame(width: 20)
                            .foregroundStyle(.secondary)
                            .accessibilityHidden(true)
                        Text(item.title)
                    }
                    .padding(.horizontal, 18)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(item.title)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 10)
    }

    private var searchBar: some View {
        let canClear = !query.isEmpty || suggestion != nil
        return GlassEffectContainer(spacing: 0) {
            HStack(spacing: 10) {
                HStack(spacing: 0) {
                    MemoSearchField(query: $query, suggestion: $suggestion, focusRequest: focusRequest)
                        .frame(maxWidth: .infinity, minHeight: 48, maxHeight: 48)
                        // UISearchTextField already reserves space before its first token.
                        .padding(.leading, 22)
                    Button {
                        query = ""
                        suggestion = nil
                        focusRequest += 1
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(.secondary)
                            .frame(width: 44, height: 48)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("Clear Search")
                    .disabled(!canClear)
                    .accessibilityHidden(!canClear)
                    .opacity(canClear ? 1 : 0)
                    .animation(fade, value: canClear)
                }
                .overlay(alignment: .leading) {
                    Button { focusRequest += 1 } label: {
                        Image(systemName: "magnifyingglass")
                            .font(.body.weight(.medium))
                            .frame(width: 44, height: 48)
                            .contentShape(Rectangle())
                    }
                    .keyboardShortcut("f", modifiers: .command)
                    .accessibilityLabel("Search")
                }
                .glassEffect(.regular, in: .capsule)

                Button {
                    UIApplication.shared.sendAction(
                        #selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil
                    )
                    dismiss()
                } label: {
                    Image(systemName: "xmark")
                        .font(.title3.weight(.medium))
                        .frame(width: 48, height: 48)
                        .contentShape(Circle())
                }
                .keyboardShortcut(.cancelAction)
                .accessibilityLabel("Close")
                .glassEffect(.regular.interactive(), in: .circle)
            }
            .buttonStyle(.plain)
        }
        .padding(8)
    }

    private var results: some View {
        let memos = suggestion?.searchesAttachments == true ? [] : memoResults
        let attachments = suggestion?.searchesAttachments == false ? [] : attachmentResults
        let empty = memos.isEmpty && attachments.isEmpty
        return ZStack(alignment: .topLeading) {
            if empty {
                ContentUnavailableView("No Results", systemImage: "magnifyingglass")
                    .padding(.top, 48)
                    .transition(.opacity)
            } else {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if !memos.isEmpty {
                        resultHeading(memos.count == 1 ? "1 Memo" : "\(memos.count) Memos")
                        memoResultsSection(memos)
                            .padding(.bottom, KubusSpacing.lg)
                    }
                    if !attachments.isEmpty {
                        resultHeading(attachments.count == 1 ? "1 Attachment" : "\(attachments.count) Attachments")
                        attachmentResultsSection(attachments)
                    }
                }
                .id(suggestion)
                .transition(.opacity)
            }
        }
        .animation(fade, value: empty)
        .animation(fade, value: suggestion)
        .padding(.horizontal, 20)
        .padding(.top, 10)
        .padding(.bottom, KubusSpacing.lg)
    }

    private func resultHeading(_ title: LocalizedStringKey) -> some View {
        Text(title)
            .font(.title3.bold())
            .contentTransition(.opacity)
            .animation(fade, value: title)
            .accessibilityAddTraits(.isHeader)
            .padding(.leading, 4)
            .padding(.bottom, 6)
    }

    private func memoResultsSection(_ memoResults: [SpaceFeedItem]) -> some View {
        LazyVStack(spacing: KubusSpacing.lg) {
            ForEach(memoResults) { item in
                MemoCard(item: item) {
                    MemoPreviewContent(store: store, item: item)
                }
                .contentShape(Rectangle())
                .onTapGesture { openedMemo = item }
                .accessibilityAction(named: Text("Open Memo")) { openedMemo = item }
            }
        }
    }

    private func attachmentResultsSection(_ attachmentResults: [KubusAttachmentItem]) -> some View {
        LazyVGrid(
            columns: [GridItem(.adaptive(minimum: 112), spacing: KubusSpacing.sm)],
            spacing: KubusSpacing.sm
        ) {
            ForEach(attachmentResults) { item in
                Button {
                    selectedAttachment = item
                } label: {
                    VStack(alignment: .leading, spacing: 6) {
                        AttachmentThumbnail(
                            item: item,
                            accessToken: store.activeAccessToken,
                            activeHost: store.activeHost,
                            height: 108
                        )
                        Text(item.filename)
                            .font(.system(.caption2, design: .monospaced))
                            .foregroundStyle(KubusColors.ink(for: colorScheme))
                            .lineLimit(1)
                    }
                    .padding(6)
                    .background(KubusColors.cardSurface(for: colorScheme))
                    .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
                }
                .buttonStyle(.plain)
            }
        }
    }
}
