import SwiftUI
import KubusShared

struct CommentSheetView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

    let store: KubusAppStore
    let parentRemoteId: String
    let parentVisibility: MemoVisibility
    let spaceName: String?
    let onPosted: () -> Void

    @State private var content: String = ""
    @State private var visibility: MemoVisibility = .private_
    @State private var isPosting: Bool = false
    @State private var errorMessage: String? = nil

    private var availableVisibilities: [MemoVisibility] {
        if spaceName != nil {
            return [.space, .private_, .protected_, .public_]
        }
        return [.private_, .protected_, .public_]
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: KubusSpacing.md) {
                HStack {
                    Text("Audience")
                        .font(.system(.caption, design: .monospaced, weight: .bold))
                        .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                    Picker("Audience", selection: $visibility) {
                        ForEach(availableVisibilities, id: \.name) { item in
                            Text(item.name).tag(item)
                        }
                    }
                    .pickerStyle(.menu)
                    Spacer()
                }
                .padding(.horizontal, KubusSpacing.lg)

                TextEditor(text: $content)
                    .font(.body)
                    .foregroundStyle(KubusColors.ink(for: colorScheme))
                    .scrollContentBackground(.hidden)
                    .padding(KubusSpacing.md)
                    .background(KubusColors.cardSurface(for: colorScheme))
                    .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
                    .padding(.horizontal, KubusSpacing.lg)

                if let errorMessage {
                    Text(errorMessage)
                        .font(.footnote)
                        .foregroundStyle(KubusColors.error(for: colorScheme))
                        .padding(.horizontal, KubusSpacing.lg)
                }

                Spacer()
            }
            .padding(.top, KubusSpacing.md)
            .background(KubusColors.canvas(for: colorScheme))
            .navigationTitle("Reply")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button {
                        Task { await post() }
                    } label: {
                        if isPosting {
                            ProgressView()
                        } else {
                            Text("Post")
                                .fontWeight(.bold)
                        }
                    }
                    .disabled(isPosting || content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .onAppear {
                visibility = spaceName != nil ? .space : parentVisibility
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func post() async {
        isPosting = true
        errorMessage = nil
        defer { isPosting = false }

        do {
            // Product Principle #4: never imply a comment is posted before the server accepts it.
            let res = try await store.facade.createComment(
                parentRemoteId: parentRemoteId,
                content: content.trimmingCharacters(in: .whitespacesAndNewlines),
                visibility: visibility,
                space: spaceName
            )
            if res.success {
                onPosted()
                dismiss()
            } else {
                errorMessage = res.errorMessage ?? String(localized: "Unable to post comment. Check your connection.")
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
