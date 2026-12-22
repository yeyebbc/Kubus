import XCTest

final class AttachmentFileTests: XCTestCase {
    func testMissingNamesUseTheMediaType() {
        let pdf = AttachmentFile.displayName(" ..\n", mimeType: "application/pdf; charset=utf-8")
        XCTAssertTrue(pdf.hasSuffix(".pdf"))
        XCTAssertFalse(pdf.hasPrefix("."))
        XCTAssertTrue(AttachmentFile.displayName("", mimeType: nil).hasSuffix(".bin"))
    }

    func testUnusualNamesCanBeSharedWithoutCollisions() throws {
        let data = Data("sample".utf8)
        for raw in ["", "../dir\\a\nb.pdf", String(repeating: "旅行📷", count: 200) + ".pdf"] {
            let name = AttachmentFile.displayName(raw, mimeType: "application/pdf")
            let first = try AttachmentFile.writeTemporaryCopy(data, named: name)
            defer { try? FileManager.default.removeItem(at: first) }
            let second = try AttachmentFile.writeTemporaryCopy(data, named: name)
            defer { try? FileManager.default.removeItem(at: second) }
            XCTAssertNotEqual(first, second)
            XCTAssertEqual(first.deletingLastPathComponent().standardizedFileURL.path,
                           FileManager.default.temporaryDirectory.standardizedFileURL.path)
            XCTAssertEqual(first.pathExtension, "pdf")
            XCTAssertEqual(try Data(contentsOf: first), data)
        }
    }
}
