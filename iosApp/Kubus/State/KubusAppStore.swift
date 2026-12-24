import Foundation
import Observation
import UIKit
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

/// Derived views share the same immutable library snapshot and search positions.
@MainActor
final class MemoLibrary {
    let items: [SpaceFeedItem]
    let search: MemoSearchIndex
    private(set) lazy var bySpace = Dictionary(grouping: items, by: \.spaceName)
    private(set) lazy var places = items.compactMap(LocatedMemo.init)
        .sorted { $0.entry.epochMillis > $1.entry.epochMillis }

    init(own: [MemoEntity], others: [SpaceMemoEntity]) {
        items = own.map(SpaceFeedItem.own) + others.map(SpaceFeedItem.other)
        search = MemoSearchIndex(own: own, others: others)
    }
}

@MainActor
@Observable
final class MemoFeed {
    enum Order { case pinned, newest, oldest }

    let items: [SpaceFeedItem]
    private var index: MemoTagIndex?
    private(set) var tags: [String] = []
    private(set) var tagNames: Set<String> = []
    @ObservationIgnored private var cached: (tag: String?, order: Order, items: [SpaceFeedItem])?

    init(items: [SpaceFeedItem]) { self.items = items }

    var loadingTags: Bool { index == nil && !items.isEmpty }

    func loadTags(using search: MemoSearchIndex, space: String) async {
        guard loadingTags else { return }
        guard let result = try? await search.tagIndex(space: space), !Task.isCancelled else { return }
        let sorted = await Self.sortedTags(result.tags)
        guard !Task.isCancelled else { return }
        tags = sorted
        tagNames = Set(sorted)
        index = result
    }

    @concurrent
    private static func sortedTags(_ tags: [String]) async -> [String] {
        tags.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }

    func filtered(by tag: String?, order: Order) -> [SpaceFeedItem] {
        if let cached, cached.tag == tag, cached.order == order { return cached.items }
        let matches = tag.flatMap { index?.matchingIds(tag: $0) }
        // Read Kotlin properties once per row, not on every sort comparison.
        let rows = items.lazy.filter { matches?.contains($0.id) ?? true }
            .map { (item: $0, pinned: $0.pinned, time: $0.epochMillis) }
        let result = rows.sorted { lhs, rhs in
            if order == .pinned && lhs.pinned != rhs.pinned { return lhs.pinned }
            if lhs.time == rhs.time { return lhs.pinned && !rhs.pinned }
            return order == .oldest ? lhs.time < rhs.time : lhs.time > rhs.time
        }.map { $0.item }
        cached = (tag, order, result)
        return result
    }
}

private extension IosSyncState {
    var lastSynced: Date? {
        lastSyncedAtMillis.map { Date(timeIntervalSince1970: $0.doubleValue / 1000) }
    }
}

@MainActor
private final class RunningSync {
    var handle: KubusFlowHandle?
}

@MainActor
@Observable
final class KubusAppStore {
    let facade: IosAppFacade

    var accounts: [Account] = []
    var currentAccount: Account? {
        didSet {
            if oldValue?.accountKey() != currentAccountKey {
                activity = (ActivityStats([]), [])
                memoRevision += 1
                rebuildLibrary()
            }
        }
    }
    private var observedMemos: [MemoEntity] = [] {
        didSet {
            memoRevision += 1
            rebuildLibrary()
        }
    }
    var memos: [MemoEntity] {
        guard observedMemos.first?.accountKey == currentAccountKey else { return [] }
        return observedMemos
    }
    private(set) var memoRevision = 0
    private(set) var activity: (stats: ActivityStats, memos: [MemoEntity]) = (ActivityStats([]), [])

    func updateActivity() async {
        let revision = memoRevision
        let entries = memos
        let stats = await ActivityStats.calculate(entries.map { $0.date.toEpochMilliseconds() })
        guard revision == memoRevision, !Task.isCancelled else { return }
        activity = (stats, entries)
    }

    private(set) var searchRevision = 0
    private(set) var library = MemoLibrary(own: [], others: [])
    private(set) var archiveSearch = MemoSearchIndex(own: [], others: [])
    var archivedMemos: [MemoEntity] = [] {
        didSet {
            archiveSearch = MemoSearchIndex(own: archivedMemos, others: [])
            searchRevision += 1
        }
    }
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
    private(set) var feed = MemoFeed(items: [])
    private(set) var searchableAttachments: [KubusAttachmentItem] = []
    var selectedTag: String? = nil
    var resources: [ResourceEntity] = [] {
        didSet { if resources != oldValue { rebuildAttachments() } }
    }
    var syncStatus: SyncStatus = SyncStatus(
        syncing: false,
        uploading: false,
        unsyncedCount: 0,
        errorMessage: nil
    )
    let spacesRefresh = ListRefresh()
    let archiveRefresh = ListRefresh()
    let resourcesRefresh = ListRefresh()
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

    private(set) var lastSynced: Date?
    var syncFailed: Bool { syncError != nil || syncStatus.errorMessage != nil }

    var visibleError: String? { errorBanner ?? syncError ?? spaceError }

    func dismissError() {
        if errorBanner != nil { errorBanner = nil }
        else if syncError != nil { syncError = nil }
        else { spaceError = nil }
    }

    @ObservationIgnored private var observation: KubusFlowHandle?
    @ObservationIgnored private var selectionRevision = 0
    @ObservationIgnored private let gracePeriod = SyncGracePeriod()
    // iOS can start the app just to sync. Loading an account then waits until it is opened.
    @ObservationIgnored private var isForeground = false
    @ObservationIgnored private var needsAccountRefresh = false
    @ObservationIgnored private var isBackgroundSyncing = false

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
        library = MemoLibrary(own: memos, others: others)
        searchRevision += 1
        rebuildFeed()
    }

    private func rebuildFeed() {
        let space = selectedSpace?.name ?? ""
        feed = MemoFeed(items: library.bySpace[space] ?? [])
    }

    private func rebuildAttachments() {
        var items = resources.map(KubusAttachmentItem.init)
        var ids = Set(items.map(\.id))
        for memo in allSpaceMemos {
            for resource in memo.parsedResources where ids.insert(resource.remoteId).inserted {
                items.append(KubusAttachmentItem(resource: resource))
            }
        }
        searchableAttachments = items
        searchRevision += 1
    }

    func capabilities(for item: SpaceFeedItem) -> MemoCapabilities? {
        switch item {
        case .own(let memo): facade.memoCapabilities(memo: memo, account: currentAccount)
        case .other(let memo): facade.spaceMemoCapabilities(memo: memo, account: currentAccount)
        }
    }

    var effectiveSelectedTag: String? {
        guard let tag = selectedTag, feed.tagNames.contains(tag) else { return nil }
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
                    self.spacesRefresh.reset()
                    self.archiveRefresh.reset()
                    self.resourcesRefresh.reset()
                    self.selectionRevision += 1
                    self.isRestoringFeed = self.isRemoteAccount
                    self.selectedSpace = nil
                    self.selectedTag = nil
                    self.spaces = []
                    self.resources = []
                    self.archivedMemos = []
                    self.lastSynced = nil
                    KubusAttachmentLoader.shared.clearCache()
                    let revision = self.selectionRevision
                    Task {
                        guard revision == self.selectionRevision else { return }
                        await self.restoreSavedHomeFeed()
                        if revision == self.selectionRevision { self.isRestoringFeed = false }
                        await self.loadLastSynced()
                        guard self.currentAccountKey == account?.accountKey() else { return }
                        if self.isForeground { await self.openAccount() } else { self.needsAccountRefresh = true }
                    }
                }
            },
            onMemos: { @MainActor [weak self] list in self?.observedMemos = list },
            onSpaceMemos: { @MainActor [weak self] list in self?.cachedSpaceMemos = list },
            onSyncStatus: { @MainActor [weak self] status in
                self?.syncStatus = status
                self?.syncError = status.errorMessage
                if !status.syncing { self?.gracePeriod.end() }
            }
        )
    }

    private func loadLastSynced() async {
        let state = try? await facade.syncState()
        guard let state, state.accountKey == currentAccountKey else { return }
        lastSynced = state.lastSynced
    }

    private func openAccount() async {
        needsAccountRefresh = false
        let key = currentAccountKey
        await refreshAccountData()
        guard isRemoteAccount, key == currentAccountKey else { return }
        if await syncMemos(force: false) {
            await loadResources()
        } else {
            // A read-only server still decides what this user may edit.
            try? await facade.refreshCurrentUser()
        }
    }

    func enterForeground() {
        guard !isForeground else { return }
        isForeground = true
        gracePeriod.end()
        if needsAccountRefresh {
            Task { await openAccount() }
        } else if isRemoteAccount && (!syncStatus.syncing || isBackgroundSyncing) {
            Task { await sync(force: false) }
        }
    }

    func enterBackground() {
        isForeground = false
        guard isRemoteAccount else { return }
        if syncStatus.syncing { gracePeriod.begin() }
        BackgroundSync.schedule()
    }

    /// Runs when iOS decides to, for about 30 seconds at most. The task is cancelled when time is up.
    func runBackgroundSync() async {
        guard let state = try? await facade.syncState() else { return }
        // Ask for the next run first, in case this one is cut short.
        BackgroundSync.schedule()
        let conditions = await BackgroundSync.currentConditions(lastSynced: state.lastSynced)
        let plan = BackgroundSync.plan(for: conditions)
        guard plan != .skip, !Task.isCancelled else { return }
        isBackgroundSyncing = true
        let synced = await backgroundSync(uploadAttachments: plan == .everything)
        isBackgroundSyncing = false
        BackgroundSync.record(success: synced)
        BackgroundSync.schedule()
        if synced { await loadLastSynced() }
    }

    private func backgroundSync(uploadAttachments: Bool) async -> Bool {
        let running = RunningSync()
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
                running.handle = facade.startBackgroundSync(uploadAttachments: uploadAttachments) { @MainActor synced in
                    continuation.resume(returning: synced.boolValue)
                }
            }
        } onCancel: {
            Task { @MainActor in running.handle?.cancel() }
        }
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
        if await syncMemos(force: force) { await refreshAccountData() }
    }

    private func syncMemos(force: Bool) async -> Bool {
        let key = currentAccountKey
        do {
            let res = try await facade.sync(force: force)
            guard key == currentAccountKey else { return false }
            syncError = res.errorMessage
            guard res.success else { return false }
            BackgroundSync.record(success: true)
            await loadLastSynced()
            return key == currentAccountKey
        } catch {
            if key == currentAccountKey { syncError = error.localizedDescription }
            return false
        }
    }

    func restoreSavedHomeFeed() async {
        guard isRemoteAccount, !currentAccountKey.isEmpty else { return }
        let revision = selectionRevision
        do {
            let cached = try await facade.cachedSpaces(accountKey: currentAccountKey)
            guard revision == selectionRevision else { return }
            if !cached.isEmpty && spaces.isEmpty { spaces = cached }
            let restored = try await facade.resolveSavedHomeFeedSpace(
                accountKey: currentAccountKey, availableSpaces: spaces, spacesConfirmedFromServer: false
            )
            guard revision == selectionRevision else { return }
            selectedSpace = restored
        } catch {
            if revision == selectionRevision { errorBanner = String(localized: "Couldn’t restore the selected space.") }
        }
    }

    func loadSpaces() async {
        let revision = selectionRevision
        let key = currentAccountKey
        guard let loaded = await spacesRefresh.load({ try await facade.listSpaces() }),
              key == currentAccountKey else { return }
        spaces = loaded
        guard !key.isEmpty, revision == selectionRevision else { return }
        let request = spacesRefresh.revision
        do {
            let confirmed = try await facade.resolveSavedHomeFeedSpace(
                accountKey: key, availableSpaces: loaded, spacesConfirmedFromServer: true
            )
            guard revision == selectionRevision, request == spacesRefresh.revision else { return }
            if selectedSpace != confirmed { selectedSpace = confirmed }
        } catch {
            if revision == selectionRevision, request == spacesRefresh.revision {
                errorBanner = String(localized: "Couldn’t restore the selected space.")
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
            do { try await facade.saveHomeFeedSpace(accountKey: key, space: space) }
            catch {
                if key == currentAccountKey { errorBanner = String(localized: "Couldn’t remember the selected space.") }
            }
            if let space, currentAccountKey == key, selectedSpace?.name == space.name {
                await syncSpace(space, accountKey: key)
            }
        }
    }

    func loadArchivedMemos() async {
        let key = currentAccountKey
        if let items = await archiveRefresh.load({ try await facade.listArchivedMemos() }), key == currentAccountKey {
            archivedMemos = items
        }
    }

    func loadResources() async {
        let key = currentAccountKey
        if let items = await resourcesRefresh.load({ try await facade.listResources() }), key == currentAccountKey {
            resources = items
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
