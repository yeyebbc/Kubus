import SwiftUI
import KubusShared

struct MeView: View {
    @Environment(\.colorScheme) private var colorScheme
    let store: KubusAppStore

    @State private var showingAddAccount: Bool = false

    @State private var accountToRemove: Account?
    @State private var removalError: String?
    @State private var isRemoving = false

    var body: some View {
        Form {
            if let current = store.currentAccount {
                Section("Active Account") {
                    HStack {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(accountTitle(current))
                                .font(.headline)
                            Text(accountSubtitle(current))
                                .font(.system(.caption, design: .monospaced))
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        KubusStatusBadge(
                            text: current is Account.Local ? String(localized: "LOCAL") : String(localized: "REMOTE"),
                            background: current is Account.Local
                                ? KubusColors.cardSurfaceElevated(for: colorScheme)
                                : KubusColors.primary(for: colorScheme),
                            foreground: current is Account.Local
                                ? KubusColors.secondaryInk(for: colorScheme)
                                : KubusColors.onPrimary(for: colorScheme)
                        )
                    }

                    if store.isRemoteAccount {
                        Button {
                            Task { await store.sync(force: true) }
                        } label: {
                            HStack {
                                Label("Sync Now", systemImage: "arrow.clockwise")
                                Spacer()
                                if store.syncStatus.syncing {
                                    ProgressView().controlSize(.small)
                                } else if store.syncStatus.unsyncedCount > 0 {
                                    Text("\(store.syncStatus.unsyncedCount) pending")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
            }

            Section("Accounts") {
                ForEach(store.accounts, id: \.self) { account in
                    let isCurrent = account.accountKey() == store.currentAccountKey
                    Button {
                        Task {
                            do { try await store.facade.switchAccount(accountKey: account.accountKey()) }
                            catch { store.errorBanner = String(localized: "Couldn’t switch accounts. Try again.") }
                        }
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(accountTitle(account))
                                    .foregroundStyle(KubusColors.ink(for: colorScheme))
                                Text(accountSubtitle(account))
                                    .font(.system(.caption2, design: .monospaced))
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            if isCurrent {
                                Image(systemName: "checkmark")
                                    .foregroundStyle(KubusColors.primary(for: colorScheme))
                            }
                        }
                    }
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        if store.accounts.count > 1 {
                            Button {
                                accountToRemove = account
                            } label: {
                                Label("Remove", systemImage: "trash")
                            }
                            .tint(.red)
                        }
                    }
                }

                Button {
                    showingAddAccount = true
                } label: {
                    Label("Add Account", systemImage: "plus.circle")
                }
            }

            Section("About Kubus") {
                LabeledContent(
                    "Version",
                    value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "2.5.0"
                )
                LabeledContent("Core", value: "KubusShared (KMP)")
                LabeledContent("Design", value: "Kubus Color × Liquid Glass")
            }
        }
        .disabled(isRemoving)
        .navigationTitle("Settings")
        .confirmationDialog("Remove account?", isPresented: Binding(
            get: { accountToRemove != nil },
            set: { if !$0 { accountToRemove = nil } }
        ), titleVisibility: .visible, presenting: accountToRemove) { account in
            Button("Remove Account", role: .destructive) {
                Task { await removeAccount(account) }
            }
            Button("Cancel", role: .cancel) {}
        } message: { account in
            if account is Account.Local {
                Text("All memos, drafts and attachments in \(accountTitle(account)) will be permanently deleted from this device.")
            } else {
                Text("Removing \(accountTitle(account)) (\(accountSubtitle(account))) deletes downloads, drafts and unsynced changes from this device. Memos on the server are kept.")
            }
        }
        .alert("Account removal error", isPresented: Binding(
            get: { removalError != nil },
            set: { if !$0 { removalError = nil } }
        )) {
            Button("OK") {}
        } message: {
            Text(removalError ?? "")
        }
        .sheet(isPresented: $showingAddAccount) {
            LoginView(store: store, isModal: true)
        }
    }

    private func removeAccount(_ account: Account) async {
        let key = account.accountKey()
        guard !isRemoving, store.accounts.count > 1,
              store.accounts.contains(where: { $0.accountKey() == key }) else { return }
        isRemoving = true
        defer { isRemoving = false }
        do {
            let result = try await store.facade.removeAccount(accountKey: key)
            store.cleanupPending = !result.success
            KubusAttachmentLoader.shared.clearCache()
        } catch {
            removalError = error.localizedDescription
        }
    }

    private func accountTitle(_ account: Account) -> String {
        switch account {
        case let v0 as Account.MemosV0:
            return v0.info.name.isEmpty ? v0.info.host : v0.info.name
        case let v1 as Account.MemosV1:
            return v1.info.name.isEmpty ? v1.info.host : v1.info.name
        default:
            return String(localized: "Local Account")
        }
    }

    private func accountSubtitle(_ account: Account) -> String {
        switch account {
        case let v0 as Account.MemosV0:
            return v0.info.host
        case let v1 as Account.MemosV1:
            return v1.info.host
        default:
            return String(localized: "On-device only")
        }
    }
}
