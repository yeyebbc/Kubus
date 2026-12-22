import KubusShared
import XCTest

final class EditorDestinationTests: XCTestCase {
    @MainActor
    func testCloseDuringLookupWaitsForSpaceAndDoesNotPost() async {
        let destination = EditorDestination()
        let space = MemoSpace(name: "spaces/home", title: "Home")
        let ready = await destination.resolve(space: space, defaultVisibility: .public_) {
            XCTAssertFalse(destination.isReady)
            XCTAssertFalse(destination.requestSubmit())
            XCTAssertFalse(destination.requestExit())
            return [space]
        }
        XCTAssertTrue(destination.closeRequested)
        XCTAssertTrue(destination.requestExit())
        XCTAssertEqual(ready?.space?.name, space.name)
        XCTAssertEqual(ready?.visibility, .space)
    }

    @MainActor
    func testOfflineSpaceAndRevokedMembership() async {
        let space = MemoSpace(name: "spaces/home", title: "Home")
        let offline = EditorDestination()
        let kept = await offline.resolve(space: space, defaultVisibility: .public_) { nil }
        XCTAssertEqual(kept?.space?.name, space.name)
        XCTAssertEqual(kept?.visibility, .space)
        XCTAssertTrue(offline.requestSubmit())

        let revoked = EditorDestination()
        let fallback = await revoked.resolve(space: space, defaultVisibility: .public_) { [] }
        XCTAssertNil(fallback?.space)
        XCTAssertEqual(fallback?.visibility, .private_)

        let draft = MemoDraft(content: "Personal", visibility: MemoVisibility.public_.name,
                              photos: [.init(id: "1", filename: "photo.png")], originalContent: nil)
        XCTAssertNil(revoked.prepareDraft(draft))
        XCTAssertFalse(revoked.requestSubmit())
        let approved = revoked.prepareDraft(draft, confirmed: true)
        XCTAssertEqual(approved?.visibility, MemoVisibility.private_.name)
        XCTAssertEqual(approved?.photos, draft.photos)
        XCTAssertTrue(revoked.requestSubmit())

        let personal = EditorDestination()
        _ = await personal.resolve(space: nil, defaultVisibility: .private_) { [] }
        XCTAssertEqual(personal.prepareDraft(draft), draft)
        XCTAssertEqual(offline.prepareDraft(draft), draft)
    }

    @MainActor
    func testPersonalSkipsLookupAndExistingMemoIsImmediatelyReady() async {
        let personal = EditorDestination()
        let ready = await personal.resolve(space: nil, defaultVisibility: .protected_) {
            XCTFail("Personal posts should not request memberships")
            return []
        }
        XCTAssertEqual(ready?.visibility, .protected_)
        XCTAssertTrue(personal.requestSubmit())
        XCTAssertFalse(personal.closeRequested)
        let editing = EditorDestination()
        editing.useExistingMemo()
        XCTAssertTrue(editing.requestSubmit())
        XCTAssertTrue(editing.requestExit())
    }
}
