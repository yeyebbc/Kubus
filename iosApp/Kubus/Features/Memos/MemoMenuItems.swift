import SwiftUI
import KubusShared

struct MemoMenuState {
    var editing: SpaceFeedItem?
    var pendingDeletion: SpaceFeedItem?
    var export: MemoExport?
}

struct MemoMenuItems: View {
    let store: KubusAppStore
    let item: SpaceFeedItem
    @Binding var state: MemoMenuState
    var showsEdit = true
    var onRemoval: () -> Void = {}

    var body: some View {
        let permissions = store.capabilities(for: item)
        if showsEdit && permissions?.canEdit == true {
            Button(item.hasConflict ? "Resolve Conflict" : "Edit", systemImage: "pencil") {
                state.editing = item
            }
        }
        if permissions?.canPin == true {
            Button(item.pinned ? "Unpin" : "Pin", systemImage: item.pinned ? "pin.slash" : "pin") {
                Task { _ = await store.perform(item.pinned ? .unpin : .pin, on: item) }
            }
        }
        if permissions?.canArchive == true {
            Button("Archive", systemImage: "archivebox") {
                Task { if await store.perform(.archive, on: item) { onRemoval() } }
            }
        }
        MemoExportButtons(entries: [item], export: $state.export)
        if permissions?.canDelete == true {
            Divider()
            Button("Delete", systemImage: "trash", role: .destructive) {
                state.pendingDeletion = item
            }
        }
    }
}

extension View {
    func memoPresentations(store: KubusAppStore, state: Binding<MemoMenuState>, onRemoval: @escaping () -> Void = {}) -> some View {
        self
            .background(MemoExportPresenter(request: state.export).allowsHitTesting(false))
            .sheet(item: state.editing) { MemoEditorSheet(store: store, editingMemo: $0) }
            .alert("Delete Memo?", isPresented: Binding(
                get: { state.wrappedValue.pendingDeletion != nil },
                set: { if !$0 { state.wrappedValue.pendingDeletion = nil } }
            ), presenting: state.wrappedValue.pendingDeletion) { item in
                Button("Delete", role: .destructive) {
                    Task { if await store.perform(.deleteMemo, on: item) { onRemoval() } }
                }
                Button("Cancel", role: .cancel) {}
            }
    }
}

struct MemoPinnedBadge: View {
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        KubusStatusBadge(text: String(localized: "PINNED"),
            background: KubusColors.primary(for: scheme), foreground: KubusColors.onPrimary(for: scheme))
            .fixedSize()
    }
}

struct MemoExportButtons: View {
    let entries: [SpaceFeedItem]
    @Binding var export: MemoExport?

    var body: some View {
        Button("Export Text", systemImage: "square.and.arrow.up") {
            export = MemoExport(entries)
        }
        Button("Print", systemImage: "printer") {
            export = MemoExport(entries, printing: true)
        }
    }
}

struct MemoExport: Identifiable {
    let id = UUID()
    let text: String
    let printing: Bool

    init(_ entries: [SpaceFeedItem], printing: Bool = false) {
        self.printing = printing
        text = entries.map(\.exportText).joined(separator: "\n\n---\n\n")
    }
}

/// Keep an anchor in the originating window after the menu disappears.
private struct MemoExportPresenter: UIViewControllerRepresentable {
    @Binding var request: MemoExport?

    func makeUIViewController(context: Context) -> UIViewController { UIViewController() }

    func updateUIViewController(_ controller: UIViewController, context: Context) {
        guard let pending = request else { return }
        Task { @MainActor in
            guard pending.id == request?.id else { return }
            request = nil
            guard let view = controller.viewIfLoaded, view.window != nil else { return }
            let trailing = view.effectiveUserInterfaceLayoutDirection == .rightToLeft
                ? view.bounds.minX + 24 : view.bounds.maxX - 24
            let source = CGRect(x: trailing, y: view.bounds.minY, width: 1, height: 1)
            if pending.printing {
                let printer = UIPrintInteractionController.shared
                printer.printFormatter = UISimpleTextPrintFormatter(text: pending.text)
                printer.present(from: source, in: view, animated: true, completionHandler: nil)
            } else {
                let share = UIActivityViewController(activityItems: [pending.text], applicationActivities: nil)
                share.popoverPresentationController?.sourceView = view
                share.popoverPresentationController?.sourceRect = source
                controller.present(share, animated: true)
            }
        }
    }
}
