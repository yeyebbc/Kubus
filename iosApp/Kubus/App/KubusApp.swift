import SwiftUI
import KubusShared

@main
struct KubusApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var wasBackgrounded = false
    @State private var store = KubusAppStore()

    var body: some Scene {
        WindowGroup {
            Group {
                if store.accounts.isEmpty {
                    LoginView(store: store, isModal: false)
                } else {
                    MainShellView(store: store)
                        .id(store.currentAccountKey)
                }
            }
            .tint(KubusColors.adaptivePrimary)
            .task { await store.retryCleanup() }
            .alert("Account Cleanup Incomplete", isPresented: $store.cleanupPending) {
                Button("Retry") { Task { await store.retryCleanup() } }
                Button("Later", role: .cancel) {}
            } message: {
                Text("Some account data may still be on this device. Kubus will retry the next time it opens and before adding that account again.")
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .background { wasBackgrounded = true }
                guard phase == .active, wasBackgrounded else { return }
                wasBackgrounded = false
                if store.isRemoteAccount && !store.syncStatus.syncing {
                    Task { await store.sync(force: false) }
                }
            }
        }
    }
}
