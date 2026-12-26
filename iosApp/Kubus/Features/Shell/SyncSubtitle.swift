import SwiftUI
import KubusShared

extension View {
    /// Sync state under the navigation title, as in Mail.
    func syncSubtitle(_ store: KubusAppStore) -> some View {
        modifier(SyncSubtitle(store: store))
    }
}

private struct SyncSubtitle: ViewModifier {
    let store: KubusAppStore
    @State private var showsProgress = false
    @State private var now = Date.now

    func body(content: Content) -> some View {
        if store.isRemoteAccount {
            content
                .navigationSubtitle(text)
                .toolbar {
                    // The default large subtitle is smaller and tighter than the one in Mail.
                    ToolbarItem(placement: .largeSubtitle) {
                        Text(text)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .padding(.top, 3)
                            .padding(.bottom, 8)
                            // Without a full-width frame the bar centers this item.
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .task(id: store.syncStatus.syncing) {
                    // Saving one memo takes a moment; only a longer sync is worth reading about.
                    if store.syncStatus.syncing {
                        try? await Task.sleep(for: .milliseconds(500))
                        guard !Task.isCancelled else { return }
                    }
                    showsProgress = store.syncStatus.syncing
                }
                .task(id: store.lastSynced) {
                    while !Task.isCancelled {
                        now = .now
                        try? await Task.sleep(for: .seconds(30))
                    }
                }
        } else {
            content
        }
    }

    private var text: String {
        let status = store.syncStatus
        let pending = Int(status.unsyncedCount)
        if showsProgress && status.syncing {
            return status.uploading && pending > 0
                ? String(localized: "Uploading Notes (\(pending))…")
                : String(localized: "Downloading Notes…")
        }
        if store.syncFailed {
            return pending > 0
                ? String(localized: "Couldn’t Sync · \(pending) to Upload")
                : String(localized: "Couldn’t Sync")
        }
        if pending > 0 { return String(localized: "\(pending) to Upload") }
        guard let last = store.lastSynced else { return String(localized: "Not Synced Yet") }
        if now.timeIntervalSince(last) < 60 { return String(localized: "Updated Just Now") }
        return String(localized: "Updated \(last.formatted(.relative(presentation: .named)))")
    }
}
