import SwiftUI
import KubusShared

@main
struct KubusApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var store = KubusAppStore()

    init() {
        NavigationBarStyle.apply()
    }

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
            .onChange(of: scenePhase, initial: true) { _, phase in
                switch phase {
                case .active: store.enterForeground()
                case .background: store.enterBackground()
                default: break
                }
            }
        }
        .backgroundTask(.appRefresh(BackgroundSync.taskIdentifier)) { [store] in
            await store.runBackgroundSync()
        }
    }
}
