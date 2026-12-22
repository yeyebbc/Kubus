import CryptoKit
import KubusShared
import XCTest

final class MemoDraftTests: XCTestCase {
    private let directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
    private let draft = MemoDraft(content: "Note", visibility: "PRIVATE",
                                  photos: [.init(id: "a", filename: "a.png")], originalContent: nil)

    override func tearDownWithError() throws {
        try MemoDraft.remove(directory)
    }

    func testCreationIDSurvivesRecoveryAndOldDraftsRemainReadable() throws {
        let url = directory.appending(path: "post.json")
        try draft.write(url)
        XCTAssertNil(try MemoDraft.read(url)?.creationID)
        var pending = draft
        pending.creationID = UUID().uuidString
        try pending.write(url)
        XCTAssertEqual(try MemoDraft.read(url)?.creationID, pending.creationID)
        XCTAssertFalse(pending.matchesSavedEdit(content: "Note", visibility: "PRIVATE", attached: ["a"]))
    }

    func testRestoredEditRequiresMatchingTextVisibilityAndAllPhotosToCountAsSaved() {
        let edit = MemoDraft(content: "Edited", visibility: "PRIVATE", photos: draft.photos, originalContent: "Note")
        XCTAssertTrue(edit.matchesSavedEdit(content: "Edited", visibility: "PRIVATE", attached: ["old", "a"]))
        XCTAssertFalse(edit.matchesSavedEdit(content: "Edited", visibility: "PRIVATE", attached: ["old"]))
        XCTAssertFalse(edit.matchesSavedEdit(content: "Edited", visibility: "PUBLIC", attached: ["a"]))
        XCTAssertFalse(edit.matchesSavedEdit(content: "Other", visibility: "PRIVATE", attached: ["a"]))
    }

    func testDraftDetectsVisibilityAndSpaceChangesEvenWithSameTextAndTime() throws {
        let base = MemoDraft.Revision(visibility: "PUBLIC", space: "", modified: 1)
        let legacy = MemoDraft(content: "Edited", visibility: "PUBLIC", photos: [], originalContent: "Note")
        XCTAssertTrue(legacy.conflicts(with: "Note", revision: base))
        var saved = legacy
        saved.revision = base
        let file = directory.appending(path: "edit.json")
        try saved.write(file)
        let restored = try XCTUnwrap(MemoDraft.read(file))
        XCTAssertFalse(restored.conflicts(with: "Note", revision: base))
        XCTAssertTrue(restored.conflicts(with: "New text", revision: base))
        XCTAssertTrue(restored.conflicts(with: "Note", revision: .init(visibility: "PRIVATE", space: "", modified: 1)))
        XCTAssertTrue(restored.conflicts(with: "Note", revision: .init(visibility: "PUBLIC", space: "spaces/a", modified: 1)))
        XCTAssertTrue(restored.conflicts(with: "Note", revision: .init(visibility: "PUBLIC", space: "", modified: 2)))
        XCTAssertFalse(draft.conflicts(with: nil, revision: nil))
    }

    func testCanRetryAReadWithoutReplacingTheOriginal() throws {
        let file = directory.appending(path: "note.json")
        XCTAssertNil(try MemoDraft.read(file))
        try draft.write(file)
        let original = try Data(contentsOf: file)
        try FileManager.default.removeItem(at: file)
        try FileManager.default.createDirectory(at: file, withIntermediateDirectories: false)
        XCTAssertThrowsError(try MemoDraft.read(file))
        try FileManager.default.removeItem(at: file)
        try original.write(to: file)
        XCTAssertEqual(try MemoDraft.read(file), draft)
    }

    func testNewDraftPreservesCorruptBytesAndCanBeReopened() throws {
        let file = directory.appending(path: "note.json")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let broken = Data("{truncated".utf8)
        try broken.write(to: file)
        XCTAssertThrowsError(try MemoDraft.read(file))
        let copy = try MemoDraft.setAside(file)
        try draft.write(file)
        XCTAssertEqual(try MemoDraft.read(file), draft)
        XCTAssertEqual(try Data(contentsOf: copy), broken)
    }

    func testRepeatedAccountCleanupRemovesOnlyItsOwnDraftsIncludingRecoveryCopies() throws {
        let account = "memos:http://nas:5230/:users/甲"
        let oldKey = SHA256.hash(data: Data(account.utf8)).map { String(format: "%02x", $0) }.joined()
        let folder = directory.appending(path: "MemoDrafts").appending(path: oldKey)
        let file = folder.appending(path: "note.json")
        let other = directory.appending(path: "MemoDrafts/other/note.json")
        try draft.write(file)
        try draft.write(other)
        try MemoDraft.setAside(file)
        try draft.write(file)
        let storage = IosFileStorage(baseDirectoryPath: directory.appending(path: "Kubus").path)
        storage.deleteAccountFiles(accountKey: account)
        storage.deleteAccountFiles(accountKey: account)
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
        XCTAssertEqual(try MemoDraft.read(other), draft)
    }
}
