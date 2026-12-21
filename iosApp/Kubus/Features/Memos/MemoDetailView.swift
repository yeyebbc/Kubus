import SwiftUI
import KubusShared

extension SpaceFeedItem {
    var model: any MemoRepresentable {
        switch self {
        case .own(let memo): memo
        case .other(let memo): memo.toMemo()
        }
    }

    var attachments: [KubusAttachmentItem] {
        switch self {
        case .own(let memo): memo.resources.map(KubusAttachmentItem.init)
        case .other(let memo): memo.parsedResources.map(KubusAttachmentItem.init)
        }
    }
}

struct MemoDetailView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

    let store: KubusAppStore
    let original: SpaceFeedItem

    private var current: SpaceFeedItem? {
        switch original {
        case .own(let memo):
            guard memo.accountKey == store.currentAccountKey else { return nil }
            if memo.archived { return original }
            return store.memos.first { $0.identifier == memo.identifier && $0.accountKey == memo.accountKey }
                .map(SpaceFeedItem.own)
        case .other(let memo):
            return store.allSpaceMemos.first { $0.accountKey == memo.accountKey && $0.remoteId == memo.remoteId }
                .map(SpaceFeedItem.other)
        }
    }

    @State private var comments: [Memo] = []
    @State private var isLoadingComments: Bool = false
    @State private var menu = MemoMenuState()
    @State private var showingCommentSheet: Bool = false
    @State private var selectedAttachment: KubusAttachmentItem? = nil

    var body: some View {
        Group {
            if let current {
                detail(current)
            } else {
                ContentUnavailableView("Memo Unavailable", systemImage: "note.text")
            }
        }
        .memoPresentations(store: store, state: $menu) { dismiss() }
    }

    private func detail(_ item: SpaceFeedItem) -> some View {
        let memo = item.model
        let permissions = store.capabilities(for: item)
        return ScrollView {
            VStack(alignment: .leading, spacing: KubusSpacing.lg) {
                VStack(alignment: .leading, spacing: KubusSpacing.md) {
                    HStack(spacing: KubusSpacing.sm) {
                        Text(formatTimestamp(memo.date.toEpochMilliseconds()))
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))

                        if memo.pinned { MemoPinnedBadge() }

                        Spacer()

                        KubusStatusBadge(
                            text: memo.visibility.name,
                            background: KubusColors.cardSurfaceElevated(for: colorScheme),
                            foreground: KubusColors.secondaryInk(for: colorScheme)
                        )
                    }

                    if case .other(let entity) = item, let author = entity.creatorName, !author.isEmpty {
                        Text(author).font(.subheadline.bold())
                    }
                    if !memo.content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        SavedMemoMarkdown(store: store, item: item)
                    }

                    let attachments = item.attachments
                    if !attachments.isEmpty {
                        MemoAttachmentsView(
                            items: attachments,
                            accessToken: store.activeAccessToken,
                            activeHost: store.activeHost,
                            onSelect: { selectedAttachment = $0 }
                        )
                    }

                    if let loc = memo.location {
                        HStack(spacing: 6) {
                            Image(systemName: "mappin.and.ellipse")
                            Text(loc.placeholder.isEmpty ? "\(loc.latitude), \(loc.longitude)" : loc.placeholder)
                        }
                        .font(.system(.caption, design: .monospaced))
                        .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                    }
                }
                .padding(KubusSpacing.lg)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(KubusColors.cardSurface(for: colorScheme))
                .clipShape(RoundedRectangle(cornerRadius: KubusRadius.lg))

                if permissions?.canReply == true, let remoteId = memo.remoteId {
                    VStack(alignment: .leading, spacing: KubusSpacing.md) {
                        HStack {
                            Text("COMMENTS")
                                .font(.system(.caption, design: .monospaced, weight: .bold))
                                .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                            Spacer()
                            Button {
                                showingCommentSheet = true
                            } label: {
                                Label("Reply", systemImage: "bubble.left.and.bubble.right")
                                    .font(.system(.caption, design: .monospaced, weight: .bold))
                                    .foregroundStyle(KubusColors.onNeonLime)
                            }
                            .buttonStyle(.glassProminent)
                            .tint(KubusColors.neonLime)
                        }

                        if isLoadingComments {
                            ProgressView()
                                .frame(maxWidth: .infinity)
                        } else if comments.isEmpty {
                            Text("No comments yet.")
                                .font(.footnote)
                                .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                        } else {
                            ForEach(comments, id: \.remoteId) { comment in
                                VStack(alignment: .leading, spacing: KubusSpacing.xs) {
                                    HStack {
                                        Text(comment.creator?.name ?? String(localized: "Member"))
                                            .font(.system(.caption, design: .monospaced, weight: .bold))
                                            .foregroundStyle(KubusColors.primary(for: colorScheme))
                                        Spacer()
                                        Text(formatTimestamp(comment.date.toEpochMilliseconds()))
                                            .font(.system(.caption2, design: .monospaced))
                                            .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                                    }
                                    MemoMarkdown(content: comment.content, host: store.activeHost)
                                        .font(.subheadline)
                                }
                                .padding(KubusSpacing.md)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(KubusColors.cardSurface(for: colorScheme))
                                .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
                            }
                        }
                    }
                    .task(id: remoteId) {
                        await loadComments(remoteId: remoteId)
                    }
                }
            }
            .padding(KubusSpacing.lg)
        }
        .background(KubusColors.canvas(for: colorScheme))
        .navigationTitle("Memo")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if permissions?.canEdit == true {
                    Button(item.hasConflict ? "Resolve Conflict" : "Edit", systemImage: "pencil") {
                        menu.editing = item
                    }
                }
                Menu {
                    MemoMenuItems(store: store, item: item, state: $menu, showsEdit: false) { dismiss() }
                } label: {
                    Label("More", systemImage: "ellipsis.circle")
                }
            }
        }
        .sheet(isPresented: $showingCommentSheet) {
            if let remoteId = memo.remoteId {
                CommentSheetView(
                    store: store,
                    parentRemoteId: remoteId,
                    parentVisibility: memo.visibility,
                    spaceName: item.spaceName.isEmpty ? nil : item.spaceName
                ) {
                    Task { await loadComments(remoteId: remoteId) }
                }
            }
        }
        .fullScreenCover(item: $selectedAttachment) { item in
            AttachmentLightboxView(
                item: item,
                accessToken: store.activeAccessToken,
                activeHost: store.activeHost
            )
        }
    }

    private func loadComments(remoteId: String) async {
        isLoadingComments = true
        defer { isLoadingComments = false }
        if let res = try? await store.facade.listComments(parentRemoteId: remoteId, pageSize: 50, pageToken: nil) {
            comments = res.comments
        }
    }
}
