import SwiftUI
import KubusShared

struct LoginView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

    let store: KubusAppStore
    let isModal: Bool

    @State private var host: String = ""
    @State private var accessToken: String = ""
    @State private var accountLabel: String = ""
    @State private var isSubmitting: Bool = false
    @State private var errorMessage: String? = nil
    @State private var pendingHigherVersionMessage: String? = nil

    @State private var pendingHttpHost: String?
    @State private var confirmedHttpHost: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    VStack(alignment: .leading, spacing: KubusSpacing.xs) {
                        HStack(spacing: KubusSpacing.sm) {
                            KubusStatusBadge(
                                text: "KUBUS",
                                background: KubusColors.primary(for: colorScheme),
                                foreground: KubusColors.onPrimary(for: colorScheme)
                            )
                            KubusStatusBadge(
                                text: "MEMOS",
                                background: KubusColors.neonLime,
                                foreground: KubusColors.onNeonLime
                            )
                        }
                        Text("Connect to your Memos instance")
                            .font(.title3.bold())
                            .padding(.top, KubusSpacing.xs)
                        Text("Write shared Markdown notes in Spaces or keep personal notes offline on this device.")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, KubusSpacing.xs)
                }

                Section("Server") {
                    TextField("https://memos.example.com", text: $host)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                    SecureField("Access Token", text: $accessToken)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    TextField("Account Label (Optional)", text: $accountLabel)
                }
                .disabled(isSubmitting)

                if let errorMessage {
                    Section {
                        Text(errorMessage)
                            .font(.footnote)
                            .foregroundStyle(KubusColors.error(for: colorScheme))
                    }
                }

                Section {
                    Button {
                        confirmedHttpHost = nil
                        Task { await submit(allowHigherV1Version: false) }
                    } label: {
                        HStack {
                            Spacer()
                            if isSubmitting {
                                ProgressView()
                            } else {
                                Text("Sign In")
                                    .fontWeight(.semibold)
                            }
                            Spacer()
                        }
                    }
                    .disabled(isSubmitting || host.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || accessToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                    Button("Continue with Local Account") {
                        Task { await createLocal() }
                    }
                    .disabled(isSubmitting)
                }
            }
            .page(isModal ? "Add Account" : "Kubus", isModal ? .inline : .large)
            .toolbar {
                if isModal {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { dismiss() }
                    }
                }
            }
            .alert("Connect over HTTP?", isPresented: Binding(
                get: { pendingHttpHost != nil },
                set: { if !$0 { pendingHttpHost = nil } }
            ), presenting: pendingHttpHost) { server in
                Button("Continue over HTTP", role: .destructive) {
                    confirmedHttpHost = server
                    Task { await submit(allowHigherV1Version: false) }
                }
                Button("Cancel", role: .cancel) {}
            } message: { server in
                Text("\(server) uses an unencrypted connection. Anyone monitoring this network could read your access token and memos. Use HTTPS if available.")
            }
            .alert(
                "Newer Memos Version",
                isPresented: Binding(
                    get: { pendingHigherVersionMessage != nil },
                    set: { if !$0 { pendingHigherVersionMessage = nil } }
                )
            ) {
                Button("Continue Anyway") {
                    pendingHigherVersionMessage = nil
                    Task { await submit(allowHigherV1Version: true) }
                }
                Button("Cancel", role: .cancel) {
                    pendingHigherVersionMessage = nil
                }
            } message: {
                Text(pendingHigherVersionMessage ?? "")
            }
        }
    }

    private func submit(allowHigherV1Version: Bool) async {
        guard !isSubmitting else { return }
        guard let host = store.facade.normalizeHost(raw: host) else {
            errorMessage = String(localized: "Enter a server address such as https://memos.example.com.")
            return
        }
        if host.hasPrefix("http://"), confirmedHttpHost != host {
            pendingHttpHost = host
            return
        }
        isSubmitting = true
        errorMessage = nil
        defer { isSubmitting = false }

        do {
            if !allowHigherV1Version {
                let check = try await store.facade.checkLoginCompatibility(host: host)
                if check.status == "requires_confirmation" {
                    pendingHigherVersionMessage = check.message
                    return
                }
                if check.status == "unsupported" {
                    errorMessage = check.message ?? String(localized: "Unsupported Memos server version.")
                    return
                }
            }
            let result = try await store.facade.loginWithAccessToken(
                host: host,
                accessToken: accessToken,
                accountLabel: accountLabel,
                allowHigherV1Version: allowHigherV1Version,
                confirmedHttpHost: confirmedHttpHost
            )
            if result.success {
                if isModal { dismiss() }
            } else {
                errorMessage = result.errorMessage ?? String(localized: "Sign in failed.")
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func createLocal() async {
        isSubmitting = true
        defer { isSubmitting = false }
        let res = try? await store.facade.createLocalAccount()
        if res?.success == true, isModal {
            dismiss()
        } else if let msg = res?.errorMessage {
            errorMessage = msg
        }
    }
}
