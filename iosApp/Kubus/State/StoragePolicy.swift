import Foundation
import KubusShared

enum StoragePolicy {
    private static let directory = URL(fileURLWithPath: IosFileStorage.companion.defaultAppSupportDirectory(), isDirectory: true)

    // Background sync opens the database and settings while the device is locked.
    static func prepare() {
        let manager = FileManager.default
        let existing = (try? manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
        for url in [directory] + existing where !url.hasDirectoryPath || url == directory {
            do {
                try manager.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication], ofItemAtPath: url.path)
            } catch {
                NSLog("Kubus could not set file protection (%ld)", (error as NSError).code)
            }
        }
    }

    struct Attachment: Sendable {
        let url: URL
        let canRedownload: Bool

        init?(_ resource: ResourceEntity, syncedMemos: Set<String>) {
            guard let local = resource.localUri, let file = URL(string: local), file.isFileURL else { return nil }
            url = file
            canRedownload = Self.isRemoteCopy(remoteID: resource.remoteId, uri: resource.uri,
                                               synced: resource.memoId.map(syncedMemos.contains) == true)
        }

        static func isRemoteCopy(remoteID: String?, uri: String, synced: Bool) -> Bool {
            guard synced, remoteID?.isEmpty == false, !uri.isEmpty, let url = URL(string: uri) else { return false }
            return url.scheme == nil || ["http", "https"].contains(url.scheme?.lowercased() ?? "")
        }
    }

    @concurrent
    static func apply(to files: [Attachment]) async {
        let root = directory.appending(path: "resources").resolvingSymlinksInPath()
        for file in files {
            if Task.isCancelled { return }
            var url = file.url.resolvingSymlinksInPath()
            guard url.path.hasPrefix(root.path + "/") else { continue }
            do {
                let current = try url.resourceValues(forKeys: [.isExcludedFromBackupKey, .fileProtectionKey])
                if current.allValues[.fileProtectionKey] as? URLFileProtection != .complete {
                    try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: url.path)
                }
                if current.isExcludedFromBackup != file.canRedownload {
                    var flags = URLResourceValues()
                    flags.isExcludedFromBackup = file.canRedownload
                    try url.setResourceValues(flags)
                }
            } catch {
                NSLog("Kubus could not update attachment protection (%ld)", (error as NSError).code)
            }
        }
    }
}
