import CryptoKit
import Foundation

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

    private static func key(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    private static func folder(_ accountKey: String) -> URL {
        URL.applicationSupportDirectory.appending(path: "MemoDrafts").appending(path: key(accountKey))
    }

    static func file(accountKey: String, destination: String) -> URL {
        folder(accountKey).appending(path: key(destination) + ".json")
    }

    static func removeAll(accountKey: String) throws {
        try remove(folder(accountKey))
    }

    static func remove(_ url: URL) throws {
        if FileManager.default.fileExists(atPath: url.path) {
            try FileManager.default.removeItem(at: url)
        }
    }

    static func read(_ url: URL) throws -> Self? {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        return try JSONDecoder().decode(Self.self, from: Data(contentsOf: url))
    }

    func write(_ url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(self).write(to: url, options: [.atomic, .completeFileProtection])
    }
}
