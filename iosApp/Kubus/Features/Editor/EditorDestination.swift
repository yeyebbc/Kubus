import KubusShared
import Observation

/// SwiftUI disables posting during lookup. An explicit close can still be queued by the shared machine.
@MainActor
@Observable
final class EditorDestination {
    private var machine: MemoDestinationStateMachine?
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
        closeRequested = queued == .exit
        isReady = true
        return ready
    }

    func requestExit() -> Bool { machine?.requestExit() ?? isReady }

    func requestSubmit() -> Bool { isReady && (machine?.requestSubmit() ?? true) }
}
