import KubusShared
import SwiftUI
import XCTest

final class StoreLifecycleTests: XCTestCase {
    @MainActor
    func testSubscriptionsDeliverOnMainActorAndCancelIndependently() async {
        let facade = IosAppFacade(graph: IosSharedGraphFactory.shared.create(strings: IosAppStrings.shared))
        let ready = XCTestExpectation(description: "All store flows delivered")
        var received = Set<String>()
        func observe(_ deliver: @escaping @MainActor (String) -> Void) -> KubusFlowHandle {
            facade.observe(
                onAccounts: { @MainActor _ in deliver("accounts") },
                onCurrentAccount: { @MainActor _ in deliver("current") },
                onMemos: { @MainActor _ in deliver("memos") },
                onSpaceMemos: { @MainActor _ in deliver("spaces") },
                onSyncStatus: { @MainActor _ in deliver("sync") }
            )
        }
        let cancelled = observe { _ in XCTFail("Callback after cancellation") }
        cancelled.cancel()
        let active = observe { name in
            MainActor.assertIsolated()
            if received.insert(name).inserted && received.count == 5 { ready.fulfill() }
        }
        defer { active.cancel() }
        let result = await XCTWaiter.fulfillment(of: [ready], timeout: 10)
        XCTAssertEqual(result, .completed)
    }

    @MainActor
    func testReusedTextViewWritesToTheLatestBinding() {
        let editor = MarkdownEditor()
        let view = UITextView()
        var first = "First"
        var second = "Second"
        MarkdownTextView(text: Binding(get: { first }, set: { first = $0 }), editor: editor).bind(view)
        MarkdownTextView(text: Binding(get: { second }, set: { second = $0 }), editor: editor).bind(view)
        XCTAssertEqual(view.text, "Second")
        view.text = "Edited"
        editor.textViewDidChange(view)
        XCTAssertEqual(first, "First")
        XCTAssertEqual(second, "Edited")
    }

    func testOnlySyncedRemoteCopiesAreExcludedFromBackup() {
        let remote = StoragePolicy.Attachment.isRemoteCopy
        XCTAssertFalse(remote(nil, "file:///local.jpg", true))
        XCTAssertFalse(remote("a", "/resources/a", false))
        XCTAssertFalse(remote("a", "file:///photo.jpg", true))
        XCTAssertFalse(remote("a", "", true))
        XCTAssertTrue(remote("a", "/resources/a", true))
        XCTAssertTrue(remote("a", "http://nas:5230/resources/a", true))
    }
}
