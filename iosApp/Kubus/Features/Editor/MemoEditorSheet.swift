import SwiftUI
import PhotosUI
import ImageIO
import UniformTypeIdentifiers
import KubusShared

struct MemoEditorSheet: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

    @Environment(\.scenePhase) private var scenePhase

    let store: KubusAppStore
    let editingMemo: SpaceFeedItem?

    private var sharedMemo: SpaceMemoEntity? {
        if case .other(let memo) = editingMemo { return memo }
        return nil
    }

    @State private var markdownEditor = MarkdownEditor()
    @State private var content: String = ""
    @State private var selectedSpace: MemoSpace? = nil
    @State private var visibility: MemoVisibility = .private_
    @State private var isPreviewMode: Bool = false
    @State private var isSaving: Bool = false
    @State private var destinationReady: Bool = false
    @State private var stateMachine: MemoDestinationStateMachine? = nil
    @State private var errorMessage: String? = nil
    @State private var selectedPhotoItem: PhotosPickerItem? = nil
    @State private var photos: [MemoDraft.Photo] = []
    @State private var originalVisibility: MemoVisibility = .private_
    @State private var editorAccount = ""
    @State private var draftURL: URL?
    @State private var confirmingClose = false
    @State private var draftConflict = false

    private var attachedFilenames: [String] {
        (editingMemo?.attachments.map(\.filename) ?? []) + photos.map(\.filename)
    }

    private var isBusy: Bool { isSaving || selectedPhotoItem != nil }
    private var isDirty: Bool {
        destinationReady && (content != (editingMemo?.content ?? "") || visibility != originalVisibility || !photos.isEmpty)
    }

    private var draft: MemoDraft {
        MemoDraft(content: content, visibility: visibility.name, photos: photos, originalContent: editingMemo?.content)
    }

    private var availableVisibilities: [MemoVisibility] {
        if selectedSpace != nil || editingMemo?.spaceName.isEmpty == false {
            return [.space, .private_, .protected_, .public_]
        }
        return [.private_, .protected_, .public_]
    }

    var body: some View {
        if let sharedMemo, sharedMemo.hasConflict {
            SpaceConflictResolverView(store: store, entity: sharedMemo)
        } else {
            editor
        }
    }

    private var editor: some View {
        NavigationStack {
            VStack(spacing: KubusSpacing.md) {
                HStack(spacing: KubusSpacing.sm) {
                    Menu {
                        Picker("Visibility", selection: $visibility) {
                            ForEach(availableVisibilities, id: \.name) { vis in
                                Text(vis == .space ? String(localized: "Members Only") : vis.name).tag(vis)
                            }
                        }
                    } label: {
                        Label(visibility == .space ? String(localized: "Visibility") : visibility.name,
                              systemImage: visibility == .private_ ? "lock" : "eye")
                            .font(.system(.caption, design: .monospaced, weight: .semibold))
                            .foregroundStyle(KubusColors.ink(for: colorScheme))
                            .padding(.horizontal, 10)
                            .frame(minHeight: 44)
                    }
                    .glassEffect(.regular.interactive(), in: .capsule)
                    .disabled(!destinationReady)

                    Spacer()

                    Picker("Mode", selection: $isPreviewMode) {
                        Text("Write").tag(false)
                        Text("Preview").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .frame(width: 150)
                }
                .padding(.horizontal, KubusSpacing.lg)

                if !destinationReady {
                    HStack(spacing: KubusSpacing.sm) {
                        ProgressView().controlSize(.small)
                        Text("Resolving posting destination…")
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                        Spacer()
                    }
                    .padding(.horizontal, KubusSpacing.lg)
                }

                if isPreviewMode {
                    ScrollView {
                        MemoMarkdown(
                            content: content.isEmpty ? "_Nothing to preview_" : content,
                            host: store.activeHost,
                            onToggle: { offset in
                                if let updated = MarkdownChecklist.shared.toggle(source: content, offset: offset) {
                                    content = updated
                                }
                            }
                        )
                        .padding(KubusSpacing.lg)
                    }
                    .background(KubusColors.cardSurface(for: colorScheme))
                    .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
                    .padding(.horizontal, KubusSpacing.lg)
                } else {
                    MarkdownTextView(text: $content, editor: markdownEditor)
                        .padding(KubusSpacing.md)
                        .background(KubusColors.cardSurface(for: colorScheme))
                        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
                        .padding(.horizontal, KubusSpacing.lg)
                }

                if selectedPhotoItem != nil {
                    ProgressView("Importing photo…").controlSize(.small)
                }
                if !attachedFilenames.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: KubusSpacing.sm) {
                            ForEach(attachedFilenames.indices, id: \.self) { index in
                                KubusStatusBadge(
                                    text: attachedFilenames[index],
                                    background: KubusColors.cardSurfaceElevated(for: colorScheme),
                                    foreground: KubusColors.ink(for: colorScheme)
                                )
                            }
                        }
                        .padding(.horizontal, KubusSpacing.lg)
                    }
                }

                if let errorMessage {
                    Text(errorMessage)
                        .font(.footnote)
                        .foregroundStyle(KubusColors.error(for: colorScheme))
                        .padding(.horizontal, KubusSpacing.lg)
                }

                if !isPreviewMode {
                    MarkdownToolbar(editor: markdownEditor, allowsPhotos: sharedMemo == nil && selectedPhotoItem == nil, photo: $selectedPhotoItem)
                        .padding(.horizontal, KubusSpacing.lg)
                        .padding(.bottom, KubusSpacing.sm)
                }
            }
            .disabled(!destinationReady || isSaving)
            .padding(.top, KubusSpacing.md)
            .background(KubusColors.canvas(for: colorScheme))
            .navigationTitle(editingMemo == nil ? "New Memo" : "Edit Memo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { handleClose() }
                        .disabled(isBusy)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button {
                        handleSubmit()
                    } label: {
                        if isSaving {
                            ProgressView()
                        } else {
                            Text(editingMemo == nil ? "Post" : "Save")
                                .fontWeight(.bold)
                        }
                    }
                    .disabled(isBusy || !destinationReady || (content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachedFilenames.isEmpty))
                }
            }
            .interactiveDismissDisabled(isDirty || isBusy)
            .confirmationDialog("Unsaved changes", isPresented: $confirmingClose, titleVisibility: .visible) {
                Button("Save Draft") {
                    if persistDraft() { dismiss() }
                }
                Button("Discard Changes", role: .destructive) { Task { await discardDraft() } }
                Button("Keep Editing", role: .cancel) {}
            }
            .alert("Memo changed since this draft was saved", isPresented: $draftConflict) {
                Button("Review Draft") {}
                Button("Discard Draft", role: .destructive) { Task { await discardDraft() } }
            } message: {
                Text("Review the draft before saving. Saving will replace the current memo text.")
            }
            .task {
                guard !destinationReady else { return }
                editorAccount = store.currentAccountKey
                await initializeEditor()
            }
            .task(id: draft) {
                do { try await Task.sleep(for: .milliseconds(500)) } catch { return }
                persistDraft()
            }
            .onDisappear { persistDraft() }
            .onChange(of: scenePhase) { _, phase in
                if phase != .active { persistDraft() }
            }
            .onChange(of: selectedPhotoItem) { _, newItem in
                guard let newItem else { return }
                Task { await attachPhoto(newItem) }
            }
        }
    }

    private func initializeEditor() async {
        if let editing = editingMemo {
            content = editing.content
            visibility = editing.model.visibility
            restoreDraft()
            return
        }

        // Enforce verify-memo-destination invariant via :shared's MemoDestinationStateMachine.
        let defaultVis = store.currentAccount?.toUser().defaultVisibility ?? .private_
        let machine = MemoDestinationStateMachine(accountDefaultVisibility: defaultVis)
        stateMachine = machine

        // The open feed determines the destination, even if the last post was elsewhere.
        let destination = store.isRemoteAccount ? store.selectedSpace : nil
        let available: [MemoSpace]?
        if destination != nil {
            available = try? await store.facade.spacesForEditor(accountKey: editorAccount)
        } else {
            available = nil
        }

        let queued = machine.resolve(rememberedSpace: destination, availableSpaces: available)
        if let ready = machine.state as? MemoDestinationStateReady {
            selectedSpace = ready.space
            visibility = ready.visibility
        }
        guard !Task.isCancelled else { return }
        restoreDraft()

        switch queued {
        case .submit:
            await saveMemo()
        case .exit:
            handleClose()
        default:
            break
        }
    }

    private func restoreDraft() {
        originalVisibility = visibility
        let destination = editingMemo?.id ?? "new:\(selectedSpace?.name ?? "")"
        let url = MemoDraft.file(accountKey: editorAccount, destination: destination)
        destinationReady = true
        do {
            let saved = try MemoDraft.read(url)
            draftURL = url
            guard let saved else { return }
            content = saved.content
            visibility = availableVisibilities.first { $0.name == saved.visibility } ?? .private_
            photos = saved.photos
            draftConflict = saved.originalContent != editingMemo?.content
        } catch {
            errorMessage = String(localized: "Could not open the draft. Keep the editor open and try again.")
        }
    }

    @discardableResult
    private func persistDraft() -> Bool {
        guard let draftURL, !draftConflict, !isSaving else { return false }
        do {
            if isDirty { try draft.write(draftURL) } else { try MemoDraft.remove(draftURL) }
            return true
        } catch {
            errorMessage = String(localized: "Could not save the draft. Check available storage and try again.")
            return false
        }
    }

    private func discardDraft() async {
        guard !isBusy else { return }
        isSaving = true
        defer { isSaving = false }
        do {
            if !photos.isEmpty {
                try await store.facade.discardDraftResources(accountKey: editorAccount, resourceIdentifiers: photos.map(\.id))
            }
            if let draftURL { try MemoDraft.remove(draftURL) }
            draftURL = nil
            dismiss()
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func handleSubmit() {
        guard !isBusy else { return }
        if let machine = stateMachine, !machine.requestSubmit() {
            return
        }
        Task { await saveMemo() }
    }

    private func handleClose() {
        guard !isBusy else { return }
        if let machine = stateMachine, !machine.requestExit() {
            return
        }
        if isDirty {
            confirmingClose = true
        } else {
            persistDraft()
            dismiss()
        }
    }

    private func saveMemo() async {
        guard !isBusy, destinationReady, editorAccount == store.currentAccountKey else { return }
        guard !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachedFilenames.isEmpty else { return }
        persistDraft()
        isSaving = true
        errorMessage = nil
        defer { isSaving = false }

        do {
            let result: IosSimpleResult
            switch editingMemo {
            case .other(let memo):
                result = try await store.facade.saveSpaceMemoEdit(
                    original: memo, content: content, visibility: visibility
                )
            case .own(let editing):
                result = try await store.facade.updateMemo(
                    accountKey: editorAccount,
                    resourceIdentifiers: photos.map(\.id),
                    identifier: editing.identifier,
                    content: content,
                    visibility: visibility,
                    pinned: nil,
                    spaceName: nil,
                    locationChanged: false,
                    location: nil
                )
            case nil:
                result = try await store.facade.createMemo(
                    accountKey: editorAccount,
                    content: content,
                    visibility: visibility,
                    spaceName: selectedSpace?.name,
                    location: nil,
                    resourceIdentifiers: photos.map(\.id)
                )
                if result.success && store.isRemoteAccount {
                    try? await store.facade.rememberSpace(
                        accountKey: editorAccount,
                        space: selectedSpace
                    )
                }
            }
            if result.success {
                if let draftURL {
                    do {
                        try MemoDraft.remove(draftURL)
                    } catch {
                        store.errorBanner = String(localized: "Memo saved. Could not clear the draft.")
                    }
                }
                draftURL = nil
                if sharedMemo == nil { await store.refreshAccountData() }
                dismiss()
            } else {
                errorMessage = result.errorMessage ?? "Unable to save memo."
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func attachPhoto(_ item: PhotosPickerItem) async {
        defer { selectedPhotoItem = nil }
        do {
            guard let data = try await item.loadTransferable(type: Data.self),
                  let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let typeID = CGImageSourceGetType(source),
                  let type = UTType(typeID as String),
                  let ext = type.preferredFilenameExtension,
                  let mime = type.preferredMIMEType else {
                errorMessage = String(localized: "Could not read this photo. Choose another image.")
                return
            }
            let filename = "photo_\(UUID().uuidString.prefix(8)).\(ext)"
            let tempUrl = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
            try data.write(to: tempUrl, options: [.atomic, .completeFileProtection])
            defer { try? FileManager.default.removeItem(at: tempUrl) }
            guard let resource = try await store.facade.createResourceFromFile(
                accountKey: editorAccount,
                filename: filename,
                mimeType: mime,
                fileUrlString: tempUrl.absoluteString
            ) else {
                errorMessage = String(localized: "Could not attach the photo. Check available storage and try again.")
                return
            }
            photos.append(MemoDraft.Photo(id: resource.identifier, filename: resource.filename))
            persistDraft()
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
