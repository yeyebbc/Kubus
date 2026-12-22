import KubusShared
import Observation

/// SwiftUI disables posting during lookup. An explicit close can still be queued by the shared machine.
@MainActor
@Observable
final class EditorDestination {
    private var machine: MemoDestinationStateMachine?
    private var lostSpace = false
    private(set) var awaitingDraftChoice = false
    private(set) var isReady = false
    private(set) var closeRequested = false

    func useExistingMemo() { isReady = true }

    func resolve(space: MemoSpace?, defaultVisibility: MemoVisibility,
                 availableSpaces: () async -> [MemoSpace]?) async -> MemoDestinationStateReady? {
        let pending = MemoDestinationStateMachine(accountDefaultVisibility: defaultVisibility)
        machine = pending
        let available = space == nil ? nil : await availableSpaces()
        guard !Task.isCancelled, machine === pending else { return nil }
        let queued = pending.resolve(rememberedSpace: space, availableSpaces: available)
        guard let ready = pending.state as? MemoDestinationStateReady else { return nil }
        lostSpace = space != nil && ready.space == nil
        closeRequested = queued == .exit
        isReady = true
        return ready
    }

    func requestExit() -> Bool { machine?.requestExit() ?? isReady }

    // A revoked Space resolves to Personal, whose draft belongs to a different editing intent.
    func prepareDraft(_ draft: MemoDraft?, confirmed: Bool = false) -> MemoDraft? {
        awaitingDraftChoice = lostSpace && draft != nil && !confirmed
        guard lostSpace, let draft else { return draft }
        guard confirmed else { return nil }
        return MemoDraft(content: draft.content, visibility: MemoVisibility.private_.name,
                         photos: draft.photos, originalContent: nil, creationID: draft.creationID)
    }

    func requestSubmit() -> Bool { isReady && !awaitingDraftChoice && (machine?.requestSubmit() ?? true) }
}
