import SwiftUI
import KubusShared

struct SpaceConflictResolverView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

    let store: KubusAppStore
    let entity: SpaceMemoEntity

    @State private var choices: [Int: HunkChoice] = [:]
    @State private var isSaving = false
    @State private var errorMessage: String?

    @State private var mergeResult: ThreeWayMergeResult?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: KubusSpacing.md) {
                    Text("This Space memo was edited both on this device and on the server. Choose how to resolve each conflicting section.")
                        .font(.subheadline)
                        .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))

                    let hunks = mergeResult?.hunks ?? []
                    if let errorMessage { Text(errorMessage).foregroundStyle(KubusColors.error(for: colorScheme)) }
                    ForEach(Array(hunks.enumerated()), id: \.offset) { idx, hunk in
                        if let clean = hunk as? MergeHunk.Clean {
                            Text(clean.lines.joined(separator: "\n"))
                                .font(.system(.footnote, design: .monospaced))
                                .padding(KubusSpacing.md)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(KubusColors.cardSurface(for: colorScheme))
                                .clipShape(RoundedRectangle(cornerRadius: KubusRadius.sm))
                        } else if let conflict = hunk as? MergeHunk.Conflict {
                            conflictCard(index: idx, conflict: conflict)
                        }
                    }
                }
                .padding(KubusSpacing.lg)
            }
            .background(KubusColors.canvas(for: colorScheme))
            .onAppear {
                guard mergeResult == nil else { return }
                mergeResult = store.facade.mergeSpaceConflict(
                    base: entity.baseContent,
                    local: entity.content,
                    remote: entity.conflictRemoteContent ?? entity.content
                )
            }
            .navigationTitle("Resolve Conflict")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") {
                        Task { await applyResolution() }
                    }
                    .fontWeight(.bold)
                    .disabled(isSaving || mergeResult == nil || store.capabilities(for: .other(entity))?.canEdit != true)
                }
            }
        }
    }

    private func conflictCard(index: Int, conflict: MergeHunk.Conflict) -> some View {
        let selected = choices[index] ?? .bothRemoteFirst
        return VStack(alignment: .leading, spacing: KubusSpacing.sm) {
            KubusStatusBadge(
                text: String(localized: "Conflict \(index + 1)"),
                background: KubusColors.error(for: colorScheme),
                foreground: KubusColors.onError(for: colorScheme)
            )

            Text("Server:\n\(conflict.remoteLines.joined(separator: "\n"))")
                .font(.system(.caption, design: .monospaced))
                .foregroundStyle(KubusColors.primary(for: colorScheme))

            Text("Local:\n\(conflict.localLines.joined(separator: "\n"))")
                .font(.system(.caption, design: .monospaced))
                .foregroundStyle(KubusColors.ink(for: colorScheme))

            Picker("Choice", selection: Binding(
                get: { selected },
                set: { choices[index] = $0 }
            )) {
                Text("Server").tag(HunkChoice.remote)
                Text("Mine").tag(HunkChoice.local)
                Text("Both").tag(HunkChoice.bothRemoteFirst)
            }
            .pickerStyle(.segmented)
        }
        .padding(KubusSpacing.md)
        .background(KubusColors.cardSurface(for: colorScheme))
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
    }

    private func applyResolution() async {
        guard let mergeResult, !isSaving else { return }
        isSaving = true
        defer { isSaving = false }
        var kotlinChoices: [KotlinInt: HunkChoice] = [:]
        var conflictCounter = 0
        for (idx, hunk) in mergeResult.hunks.enumerated() {
            if hunk is MergeHunk.Conflict {
                kotlinChoices[KotlinInt(int: Int32(conflictCounter))] = choices[idx] ?? .bothRemoteFirst
                conflictCounter += 1
            }
        }
        let resolvedText = store.facade.resolveSpaceConflict(mergeResult: mergeResult, choices: kotlinChoices)
        do {
            let result = try await store.facade.saveSpaceMemoEdit(
                original: entity, content: resolvedText, visibility: entity.visibility
            )
            if result.success {
                dismiss()
            } else {
                errorMessage = result.errorMessage ?? String(localized: "Unable to save memo.")
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
