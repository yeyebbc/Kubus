import CryptoKit
import Foundation
import KubusShared

/// Drafts stay on this device, outside the memo sync queue.
struct MemoDraft: Codable, Equatable {
    struct Photo: Codable, Equatable {
        let id: String
        let filename: String
    }

    let content: String
    let visibility: String
    let photos: [Photo]
    let originalContent: String?
    var revision: Revision?
    // Reuse this local primary key across retries, including a crash after the Room commit.
    var creationID: String?

    struct Revision: Codable, Equatable {
        let visibility: String
        let space: String
        let modified: Int64
    }

    func conflicts(with content: String?, revision current: Revision?) -> Bool {
        originalContent != content || revision != current
    }

    func matchesSavedEdit(content: String, visibility: String, attached: Set<String>) -> Bool {
        originalContent != nil && self.content == content && self.visibility == visibility &&
            photos.allSatisfy { attached.contains($0.id) }
    }

    private static func key(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private static func folder(_ accountKey: String) -> URL {
        URL.applicationSupportDirectory.appending(path: "MemoDrafts")
            .appending(path: IosFileStorage.companion.draftDirectoryName(accountKey: accountKey))
    }

    static func file(accountKey: String, destination: String) -> URL {
        folder(accountKey).appending(path: key(destination) + ".json")
    }

    /// Only move the unreadable original aside when the user explicitly starts over.
    @discardableResult
    static func setAside(_ url: URL) throws -> URL {
        let backup = url.appendingPathExtension(UUID().uuidString + ".recovery")
        try FileManager.default.moveItem(at: url, to: backup)
        return backup
    }

    static func remove(_ url: URL) throws {
        if FileManager.default.fileExists(atPath: url.path) {
            try FileManager.default.removeItem(at: url)
        }
    }

    static func read(_ url: URL) throws -> Self? {
        do {
            return try JSONDecoder().decode(Self.self, from: Data(contentsOf: url))
        } catch CocoaError.fileReadNoSuchFile {
            return nil
        }
    }

    func write(_ url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(self).write(to: url, options: [.atomic, .completeFileProtection])
    }
}
