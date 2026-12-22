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

@MainActor
@Observable
final class KubusAppStore {
    let facade: IosAppFacade

    var accounts: [Account] = []
    var currentAccount: Account? = nil
    private var observedMemos: [MemoEntity] = []
    var memos: [MemoEntity] {
        guard observedMemos.first?.accountKey == currentAccountKey else { return [] }
        return observedMemos
    }
    var archivedMemos: [MemoEntity] = []
    var spaces: [MemoSpace] = []
    var selectedSpace: MemoSpace? = nil
    private var cachedSpaceMemos: [SpaceMemoEntity] = []
    var allSpaceMemos: [SpaceMemoEntity] {
        let names = Set(spaces.map(\.name))
        let key = currentAccountKey
        return cachedSpaceMemos.filter { $0.accountKey == key && names.contains($0.space) }
    }
    var tags: [String] = []
    var selectedTag: String? = nil
    var resources: [ResourceEntity] = []
    var syncStatus: SyncStatus = SyncStatus(
        syncing: false,
        unsyncedCount: 0,
        errorMessage: nil
    )
    var isLoadingSpaces: Bool = false
    private(set) var isRestoringFeed = true
    var errorBanner: String? = nil

    @ObservationIgnored nonisolated(unsafe) private var handles: [KubusFlowHandle] = []
    @ObservationIgnored private var selectionRevision = 0

    init(
        facade: IosAppFacade = IosAppFacade(
            graph: IosSharedGraphFactory.shared.create(strings: DefaultAppStrings.shared)
        )
    ) {
        self.facade = facade
        startObserving()
    }

    deinit {
        handles.forEach { $0.cancel() }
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

    var libraryItems: [SpaceFeedItem] {
        let ownIDs = Set(memos.compactMap { $0.remoteId })
        let others = allSpaceMemos.filter { !ownIDs.contains($0.remoteId) }
        return memos.map(SpaceFeedItem.own) + others.map(SpaceFeedItem.other)
    }

    func capabilities(for item: SpaceFeedItem) -> MemoCapabilities? {
        switch item {
        case .own(let memo): facade.memoCapabilities(memo: memo, account: currentAccount)
        case .other(let memo): facade.spaceMemoCapabilities(memo: memo, account: currentAccount)
        }
    }

    var activeFeedTags: [String] {
        var collected = Set<String>()
        if let space = selectedSpace {
            let ownInSpace = memos.filter { $0.space == space.name }
            let ownRemoteIds = Set(ownInSpace.compactMap { $0.remoteId })
            let othersInSpace = allSpaceMemos.filter { $0.space == space.name && !ownRemoteIds.contains($0.remoteId) }
            for memo in ownInSpace {
                collected.formUnion(facade.extractTags(markdown: memo.content))
            }
            for entity in othersInSpace {
                collected.formUnion(facade.extractTags(markdown: entity.content))
            }
        } else {
            let personal = memos.filter { memo in
                guard let space = memo.space else { return true }
                return space.isEmpty
            }
            for memo in personal {
                collected.formUnion(facade.extractTags(markdown: memo.content))
            }
        }
        return collected.sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }

    var effectiveSelectedTag: String? {
        guard let tag = selectedTag, !tag.isEmpty else { return nil }
        return activeFeedTags.contains(tag) ? tag : nil
    }

    var filteredPersonalMemos: [MemoEntity] {
        let personal = memos.filter { memo in
            guard let space = memo.space else { return true }
            return space.isEmpty
        }
        let tagged: [MemoEntity]
        if let tag = effectiveSelectedTag {
            tagged = personal.filter { facade.memoHasTag(markdown: $0.content, tag: tag) }
        } else {
            tagged = personal
        }
        return tagged.sorted { lhs, rhs in
            if lhs.pinned != rhs.pinned { return lhs.pinned && !rhs.pinned }
            return lhs.date.toEpochMilliseconds() > rhs.date.toEpochMilliseconds()
        }
    }

    func filteredSpaceFeedItems(for space: MemoSpace) -> [SpaceFeedItem] {
        let ownInSpace = memos.filter { $0.space == space.name }
        let ownRemoteIds = Set(ownInSpace.compactMap { $0.remoteId })
        let othersInSpace = allSpaceMemos.filter { $0.space == space.name && !ownRemoteIds.contains($0.remoteId) }

        let combined: [SpaceFeedItem] =
            ownInSpace.map { .own($0) } + othersInSpace.map { .other($0) }

        let tagged: [SpaceFeedItem]
        if let tag = effectiveSelectedTag {
            tagged = combined.filter { item in
                switch item {
                case .own(let memo):
                    return facade.memoHasTag(markdown: memo.content, tag: tag)
                case .other(let entity):
                    return facade.memoHasTag(markdown: entity.content, tag: tag)
                }
            }
        } else {
            tagged = combined
        }

        return tagged.sorted { lhs, rhs in
            if lhs.pinned != rhs.pinned { return lhs.pinned && !rhs.pinned }
            return lhs.epochMillis > rhs.epochMillis
        }
    }

    private func startObserving() {
        handles.append(
            facade.watchAccounts { [weak self] list in
                self?.accounts = list
            }
        )
        handles.append(
            facade.watchCurrentAccount { [weak self] account in
                guard let self else { return }
                let changed = self.currentAccount?.accountKey() != account?.accountKey()
                self.currentAccount = account
                if changed {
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
            }
        )
        handles.append(
            facade.watchMemos { [weak self] list in
                self?.observedMemos = list
            }
        )
        handles.append(
            facade.watchSpaceMemos { [weak self] list in
                self?.cachedSpaceMemos = list
            }
        )
        handles.append(
            facade.watchSyncStatus { [weak self] status in
                self?.syncStatus = status
                if let error = status.errorMessage { self?.errorBanner = error }
            }
        )
    }

    func refreshAccountData() async {
        tags = (try? await facade.listTags()) ?? []
        if isRemoteAccount {
            await loadSpaces()
            if let space = selectedSpace {
                try? await facade.syncSpace(space: space)
            }
        }
        await loadResources()
    }

    func sync(force: Bool = true) async {
        do {
            let res = try await facade.sync(force: force)
            if !res.success, let msg = res.errorMessage {
                errorBanner = msg
            } else {
                errorBanner = nil
            }
            await refreshAccountData()
        } catch {
            errorBanner = error.localizedDescription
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
        isLoadingSpaces = true
        defer { isLoadingSpaces = false }
        if let res = try? await facade.listSpaces(), res.errorMessage == nil, key == currentAccountKey {
            spaces = res.spaces
            if !key.isEmpty && revision == selectionRevision {
                let confirmed = try? await facade.resolveSavedHomeFeedSpace(
                    accountKey: currentAccountKey,
                    availableSpaces: res.spaces,
                    spacesConfirmedFromServer: true
                )
                guard revision == selectionRevision else { return }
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
                try? await facade.syncSpace(space: space)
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
        }
    }

    func perform(_ action: MemoManagementAction, on item: SpaceFeedItem) async -> Bool {
        guard capabilities(for: item)?.allows(action: action) == true else { return false }
        do {
            let result: IosSimpleResult
            switch item {
            case .own(let memo):
                result = try await facade.manageMemo(memo: memo, action: action)
            case .other(let memo):
                result = try await facade.manageSpaceMemo(memo: memo, action: action)
            }
            if !result.success { errorBanner = result.errorMessage }
            return result.success
        } catch {
            errorBanner = error.localizedDescription
            return false
        }
    }
}
