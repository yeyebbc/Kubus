import Foundation
import Observation
import KubusShared

enum SpaceFeedItem: Identifiable, Hashable {
    case own(MemoEntity)
    case other(SpaceMemoEntity)

    var id: String {
        switch self {
        case .own(let memo):
            return "own:\(memo.identifier)"
        case .other(let entity):
            return "space:\(entity.remoteId)"
        }
    }

    var pinned: Bool {
        switch self {
        case .own(let memo):
            return memo.pinned
        case .other(let entity):
            return entity.pinned
        }
    }

    var epochMillis: Int64 {
        switch self {
        case .own(let memo):
            return memo.date.toEpochMilliseconds()
        case .other(let entity):
            return entity.date.toEpochMilliseconds()
        }
    }
}

/// Replaced only when the visible entries change. Opening menus never reparses Markdown.
@MainActor
final class MemoFeed {
    let items: [SpaceFeedItem]
    private lazy var index = MemoTagIndex(contents: Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0.content) }))
    private(set) lazy var tags = index.tags.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    private lazy var pinnedFirst = items.sorted { lhs, rhs in
        if lhs.pinned != rhs.pinned { return lhs.pinned }
        return lhs.epochMillis > rhs.epochMillis
    }

    init(items: [SpaceFeedItem]) { self.items = items }

    func filtered(by tag: String?) -> [SpaceFeedItem] {
        guard let tag else { return pinnedFirst }
        let matches = index.matchingIds(tag: tag)
        return pinnedFirst.filter { matches.contains($0.id) }
    }
}

@MainActor
@Observable
final class KubusAppStore {
    let facade: IosAppFacade

    var accounts: [Account] = []
    var currentAccount: Account? {
        didSet {
            if oldValue?.accountKey() != currentAccountKey {
                cachedStats = nil
                rebuildLibrary()
            }
        }
    }
    private var observedMemos: [MemoEntity] = [] {
        didSet {
            cachedStats = nil
            rebuildLibrary()
        }
    }
    var memos: [MemoEntity] {
        guard observedMemos.first?.accountKey == currentAccountKey else { return [] }
        return observedMemos
    }
    @ObservationIgnored private var cachedStats: (day: Date, stats: ActivityStats)?
    var activityStats: ActivityStats {
        let entries = memos
        let day = Calendar.current.startOfDay(for: .now)
        if let cachedStats, cachedStats.day == day { return cachedStats.stats }
        let stats = ActivityStats(entries)
        cachedStats = (day, stats)
        return stats
    }

    var archivedMemos: [MemoEntity] = []
    var spaces: [MemoSpace] = [] {
        didSet { if spaces != oldValue { rebuildLibrary() } }
    }
    var selectedSpace: MemoSpace? {
        didSet {
            if selectedSpace?.name != oldValue?.name {
                spaceError = nil
                rebuildFeed()
            }
        }
    }
    private var cachedSpaceMemos: [SpaceMemoEntity] = [] {
        didSet { rebuildLibrary() }
    }
    private(set) var allSpaceMemos: [SpaceMemoEntity] = []
    private(set) var libraryItems: [SpaceFeedItem] = []
    private(set) var feed = MemoFeed(items: [])
    private(set) var searchableAttachments: [KubusAttachmentItem] = []
    var selectedTag: String? = nil
    var resources: [ResourceEntity] = [] {
        didSet { rebuildAttachments() }
    }
    var syncStatus: SyncStatus = SyncStatus(
        syncing: false,
        unsyncedCount: 0,
        errorMessage: nil
    )
    var isLoadingSpaces: Bool = false
    private(set) var isRestoringFeed = true
    var cleanupPending = false

    func retryCleanup() async {
        do {
            let result = try await facade.retryAccountCleanup()
            cleanupPending = !result.success
        } catch {
            cleanupPending = true
        }
    }

    var errorBanner: String?
    private var syncError: String?
    private var spaceError: String?

    var visibleError: String? { errorBanner ?? syncError ?? spaceError }

    func dismissError() {
        if errorBanner != nil { errorBanner = nil }
        else if syncError != nil { syncError = nil }
        else { spaceError = nil }
    }

    @ObservationIgnored private var observation: KubusFlowHandle?
    @ObservationIgnored private var spacesRequest = 0
    @ObservationIgnored private var selectionRevision = 0

    init(facade: IosAppFacade? = nil) {
        if facade == nil { StoragePolicy.prepare() }
        self.facade = facade ?? IosAppFacade(graph: IosSharedGraphFactory.shared.create(strings: IosAppStrings.shared))
        startObserving()
    }

    isolated deinit {
        observation?.cancel()
    }

    var isRemoteAccount: Bool {
        currentAccount != nil && !(currentAccount is Account.Local)
    }

    var currentAccountKey: String {
        currentAccount?.accountKey() ?? ""
    }

    var activeHost: String? { currentAccount?.getAccountInfo()?.host }

    var attachmentSession: AttachmentSession {
        let info = currentAccount?.getAccountInfo()
        return AttachmentSession(accountKey: currentAccountKey, host: info?.host, token: info?.accessToken)
    }

    private func rebuildLibrary() {
        let names = Set(spaces.map(\.name))
        let key = currentAccountKey
        let visible = cachedSpaceMemos.filter { $0.accountKey == key && names.contains($0.space) }
        if visible != allSpaceMemos {
            allSpaceMemos = visible
            rebuildAttachments()
        }
        let ownIDs = Set(memos.compactMap(\.remoteId))
        let others = visible.filter { !ownIDs.contains($0.remoteId) }
        libraryItems = memos.map(SpaceFeedItem.own) + others.map(SpaceFeedItem.other)
        rebuildFeed()
    }

    private func rebuildFeed() {
        let space = selectedSpace?.name ?? ""
        let items = libraryItems.filter { $0.spaceName == space }
        feed = MemoFeed(items: items)
    }

    private func rebuildAttachments() {
        var items = resources.map(KubusAttachmentItem.init)
        var ids = Set(items.map(\.id))
        for memo in allSpaceMemos {
            for resource in memo.parsedResources where ids.insert(resource.remoteId).inserted {
                items.append(KubusAttachmentItem(resource: resource))
            }
        }
        searchableAttachments = items.sorted { $0.filename.localizedStandardCompare($1.filename) == .orderedAscending }
    }

    func capabilities(for item: SpaceFeedItem) -> MemoCapabilities? {
        switch item {
        case .own(let memo): facade.memoCapabilities(memo: memo, account: currentAccount)
        case .other(let memo): facade.spaceMemoCapabilities(memo: memo, account: currentAccount)
        }
    }

    var effectiveSelectedTag: String? {
        guard let tag = selectedTag, feed.tags.contains(tag) else { return nil }
        return tag
    }

    private func startObserving() {
        observation = facade.observe(
            onAccounts: { @MainActor [weak self] list in self?.accounts = list },
            onCurrentAccount: { @MainActor [weak self] account in
                guard let self else { return }
                let changed = self.currentAccount?.accountKey() != account?.accountKey()
                self.currentAccount = account
                if changed {
                    self.errorBanner = nil
                    self.syncError = nil
                    self.spaceError = nil
                    self.spacesRequest += 1
                    self.isLoadingSpaces = false
                    self.selectionRevision += 1
                    self.isRestoringFeed = self.isRemoteAccount
                    self.selectedSpace = nil
                    self.selectedTag = nil
                    self.spaces = []
                    self.resources = []
                    self.archivedMemos = []
                    KubusAttachmentLoader.shared.clearCache()
                    if self.isRemoteAccount {
                        Task { try? await self.facade.refreshCurrentUser() }
                    }
                    let revision = self.selectionRevision
                    Task {
                        guard revision == self.selectionRevision else { return }
                        await self.restoreSavedHomeFeed()
                        if revision == self.selectionRevision { self.isRestoringFeed = false }
                        if self.currentAccountKey == account?.accountKey() {
                            await self.refreshAccountData()
                        }
                    }
                }
            },
            onMemos: { @MainActor [weak self] list in self?.observedMemos = list },
            onSpaceMemos: { @MainActor [weak self] list in self?.cachedSpaceMemos = list },
            onSyncStatus: { @MainActor [weak self] status in
                self?.syncStatus = status
                self?.syncError = status.errorMessage
            }
        )
    }

    func refreshAccountData() async {
        let key = currentAccountKey
        if isRemoteAccount {
            await loadSpaces()
            guard key == currentAccountKey else { return }
            if let space = selectedSpace { await syncSpace(space, accountKey: key) }
        }
        guard key == currentAccountKey else { return }
        await loadResources()
    }

    private func syncSpace(_ space: MemoSpace, accountKey: String) async {
        let message: String?
        do {
            let result = try await facade.syncSpace(space: space, accountKey: accountKey)
            message = result.errorMessage
        } catch {
            message = error.localizedDescription
        }
        guard currentAccountKey == accountKey, selectedSpace?.name == space.name else { return }
        spaceError = message
    }

    func sync(force: Bool = true) async {
        let key = currentAccountKey
        do {
            let res = try await facade.sync(force: force)
            guard key == currentAccountKey else { return }
            if !res.success { syncError = res.errorMessage }
            await refreshAccountData()
        } catch {
            if key == currentAccountKey { syncError = error.localizedDescription }
        }
    }

    func restoreSavedHomeFeed() async {
        guard isRemoteAccount, !currentAccountKey.isEmpty else { return }
        let revision = selectionRevision
        let cached = (try? await facade.cachedSpaces(accountKey: currentAccountKey)) ?? []
        guard revision == selectionRevision else { return }
        if !cached.isEmpty && spaces.isEmpty {
            spaces = cached
        }
        let restored = try? await facade.resolveSavedHomeFeedSpace(
            accountKey: currentAccountKey,
            availableSpaces: spaces,
            spacesConfirmedFromServer: false
        )
        guard revision == selectionRevision else { return }
        selectedSpace = restored
    }

    func loadSpaces() async {
        let revision = selectionRevision
        let key = currentAccountKey
        spacesRequest += 1
        let request = spacesRequest
        isLoadingSpaces = true
        defer { if request == spacesRequest { isLoadingSpaces = false } }
        if let res = try? await facade.listSpaces(), res.errorMessage == nil,
           request == spacesRequest, key == currentAccountKey {
            spaces = res.spaces
            if !key.isEmpty && revision == selectionRevision {
                let confirmed = try? await facade.resolveSavedHomeFeedSpace(
                    accountKey: currentAccountKey,
                    availableSpaces: res.spaces,
                    spacesConfirmedFromServer: true
                )
                guard revision == selectionRevision, request == spacesRequest else { return }
                if selectedSpace?.name != confirmed?.name || selectedSpace?.title != confirmed?.title {
                    selectedSpace = confirmed
                }
            }
        }
    }

    func selectSpace(_ space: MemoSpace?) {
        selectionRevision += 1
        isRestoringFeed = false
        selectedSpace = space
        selectedTag = nil
        let key = currentAccountKey
        guard isRemoteAccount, !key.isEmpty else { return }
        Task {
            try? await facade.saveHomeFeedSpace(accountKey: key, space: space)
            if let space, currentAccountKey == key, selectedSpace?.name == space.name {
                await syncSpace(space, accountKey: key)
            }
        }
    }

    func loadArchivedMemos() async {
        let key = currentAccountKey
        if let items = try? await facade.listArchivedMemos(), key == currentAccountKey {
            archivedMemos = items
        }
    }

    func loadResources() async {
        let key = currentAccountKey
        if let res = try? await facade.listResources(), key == currentAccountKey {
            resources = res.resources
            let synced = Set((memos + archivedMemos).filter { !$0.needsSync && !$0.isDeleted }.map(\.identifier))
            let files = resources.compactMap { StoragePolicy.Attachment($0, syncedMemos: synced) }
            if !files.isEmpty { await StoragePolicy.apply(to: files) }
        }
    }

    func perform(_ action: MemoManagementAction, on item: SpaceFeedItem) async -> Bool {
        guard capabilities(for: item)?.allows(action: action) == true else { return false }
        let key = currentAccountKey
        do {
            let result: IosSimpleResult
            switch item {
            case .own(let memo):
                result = try await facade.manageMemo(memo: memo, action: action)
            case .other(let memo):
                result = try await facade.manageSpaceMemo(memo: memo, action: action)
            }
            guard key == currentAccountKey else { return false }
            if !result.success { errorBanner = result.errorMessage }
            return result.success
        } catch {
            if key == currentAccountKey { errorBanner = error.localizedDescription }
            return false
        }
    }
}
