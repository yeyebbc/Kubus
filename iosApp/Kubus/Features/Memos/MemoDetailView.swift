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
    @State private var commentRefresh = ListRefresh()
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
                MemoCard(item: item) {
                    if item.pinned || memo.visibility != .space {
                        HStack(spacing: KubusSpacing.sm) {
                            if item.pinned { MemoPinnedBadge() }
                            Spacer()
                            if memo.visibility != .space {
                                KubusStatusBadge(
                                    text: memo.visibility.displayName,
                                    background: KubusColors.cardSurfaceElevated(for: colorScheme),
                                    foreground: KubusColors.secondaryInk(for: colorScheme)
                                )
                            }
                        }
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
                            session: store.attachmentSession,
                            onSelect: { selectedAttachment = $0 }
                        )
                    }

                    if let place = LocatedMemo(item) {
                        NavigationLink {
                            PlacesView(store: store, focus: place)
                        } label: {
                            Label(place.address, systemImage: "mappin.and.ellipse")
                                .font(.footnote)
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                .contentShape(Rectangle())
                        }
                        .accessibilityHint("Show on Map")
                    }
                }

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

                        if commentRefresh.failed {
                            RetryRow(message: "Couldn’t load comments.", refresh: commentRefresh) {
                                await loadComments(remoteId: remoteId)
                            }
                        }
                        if commentRefresh.isLoading && comments.isEmpty && !commentRefresh.failed {
                            ProgressView()
                                .frame(maxWidth: .infinity)
                        } else if comments.isEmpty && !commentRefresh.failed {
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
                session: store.attachmentSession
            )
        }
    }

    private func loadComments(remoteId: String) async {
        if let res = await commentRefresh.load({
            try await store.facade.listComments(parentRemoteId: remoteId, pageSize: 50, pageToken: nil)
        }) {
            comments = res.comments
        }
    }
}
