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
