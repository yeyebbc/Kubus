import SwiftUI

/// Only a successful response from the latest request can replace a list, even if it is empty.
@MainActor
@Observable
final class ListRefresh {
    private(set) var isLoading = false
    private(set) var failed = false
    @ObservationIgnored private(set) var revision = 0

    func reset() {
        revision += 1
        failed = false
        isLoading = false
    }

    func load<Value>(_ fetch: @MainActor () async throws -> Value) async -> Value? {
        revision += 1
        let request = revision
        isLoading = true
        defer { if revision == request { isLoading = false } }
        do {
            let value = try await fetch()
            guard revision == request, !Task.isCancelled else { return nil }
            failed = false
            return value
        } catch {
            if revision == request && !Task.isCancelled { failed = true }
            return nil
        }
    }
}

struct RetryRow: View {
    let message: LocalizedStringKey
    let refresh: ListRefresh
    let retry: @MainActor () async -> Void

    var body: some View {
        HStack(spacing: 12) {
            Text(message).font(.subheadline).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if refresh.isLoading {
                ProgressView().frame(minHeight: 44)
            } else {
                Button {
                    Task { await retry() }
                } label: {
                    Text("Retry").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
            }
        }
    }
}
