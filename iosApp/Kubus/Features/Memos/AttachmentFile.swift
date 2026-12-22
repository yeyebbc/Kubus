import Foundation
import KubusShared
import UniformTypeIdentifiers

enum AttachmentFile {
    static func displayName(_ filename: String, mimeType: String?) -> String {
        let name = AttachmentFilename.shared.displayName(filename: filename)
        guard name.isEmpty else { return name }
        let type = mimeType?.components(separatedBy: ";").first?.trimmingCharacters(in: .whitespaces)
        let ext = type.flatMap { UTType(mimeType: $0)?.preferredFilenameExtension }
        return String(localized: "Attachment") + "." + (ext ?? "bin")
    }

    static func writeTemporaryCopy(_ data: Data, named name: String) throws -> URL {
        let filename = AttachmentFilename.shared.storageName(filename: "\(UUID().uuidString)_\(name)")
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
        try data.write(to: url, options: [.atomic, .completeFileProtection])
        return url
    }
}
