import SwiftUI
import PhotosUI
import ImageIO
import UniformTypeIdentifiers
import KubusShared

extension MemoVisibility {
    var displayName: String {
        switch self {
        case .private_: String(localized: "Private")
        case .protected_: String(localized: "Protected")
        case .public_: String(localized: "Public")
        case .space: String(localized: "Members Only")
        default: name
        }
    }
}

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
    @State private var destination = EditorDestination()
    private var destinationReady: Bool { destination.isReady }
    @State private var errorMessage: String? = nil
    @State private var selectedPhotoItem: PhotosPickerItem? = nil
    @State private var photos: [MemoDraft.Photo] = []
    @State private var originalVisibility: MemoVisibility = .private_
    @State private var editorAccount = ""
    @State private var draftURL: URL?
    @State private var unreadableDraft: URL?
    @State private var confirmingClose = false
    @State private var draftConflict = false
    @State private var confirmingPersonalDraft = false
    @State private var creationID = UUID().uuidString.lowercased()
    @State private var restoringDraft = false
    @State private var unavailablePhotos: Set<String> = []

    private var attachedFilenames: [String] {
        (editingMemo?.attachments.map(\.filename) ?? []) + photos.map(\.filename)
    }

    private var isBusy: Bool { isSaving || restoringDraft || selectedPhotoItem != nil }
    private var isDirty: Bool {
        destinationReady && (content != (editingMemo?.content ?? "") || visibility != originalVisibility || !photos.isEmpty)
    }

    private var revision: MemoDraft.Revision? {
        guard let editingMemo else { return nil }
        switch editingMemo {
        case .own(let memo):
            return .init(visibility: memo.visibility.name, space: memo.space ?? "", modified: memo.lastModified.toEpochMilliseconds())
        case .other(let memo):
            return .init(visibility: memo.visibility.name, space: memo.space, modified: memo.lastModified.toEpochMilliseconds())
        }
    }

    private var draft: MemoDraft {
        MemoDraft(content: content, visibility: visibility.name, photos: photos,
                  originalContent: editingMemo?.content, revision: revision, creationID: editingMemo == nil ? creationID : nil)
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
                                Text(vis.displayName).tag(vis)
                            }
                        }
                    } label: {
                        Label(visibility == .space ? String(localized: "Visibility") : visibility.displayName,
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
                            content: content.isEmpty ? String(localized: "Nothing to preview") : content,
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

                if !unavailablePhotos.isEmpty {
                    Button("Remove Unavailable Photos") {
                        photos.removeAll { unavailablePhotos.contains($0.id) }
                        unavailablePhotos.removeAll()
                        persistDraft()
                    }
                    .buttonStyle(.bordered)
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
            .disabled(!destinationReady || restoringDraft || isSaving || unreadableDraft != nil)
            .accessibilityHidden(unreadableDraft != nil)
            .overlay {
                if let unreadableDraft { draftRecovery(unreadableDraft) }
            }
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
                    .disabled(isBusy || !destinationReady || unreadableDraft != nil || !unavailablePhotos.isEmpty || (content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachedFilenames.isEmpty))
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
            .alert("Open Personal Draft?", isPresented: $confirmingPersonalDraft) {
                Button("Open Privately") { Task { await restoreDraft(confirmed: true) } }
                Button("Close", role: .cancel) { dismiss() }
            } message: {
                Text("This space is no longer available. You have a personal draft. Opening it will set its visibility to Private.")
            }
            .alert("Memo changed since this draft was saved", isPresented: $draftConflict) {
                Button("Review Draft") {}
                Button("Discard Draft", role: .destructive) { Task { await discardDraft() } }
            } message: {
                Text("The current visibility has been kept. Review the draft before replacing the memo text.")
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
            destination.useExistingMemo()
            await restoreDraft()
            return
        }

        guard let ready = await destination.resolve(
            space: store.isRemoteAccount ? store.selectedSpace : nil,
            defaultVisibility: store.currentAccount?.toUser().defaultVisibility ?? .private_,
            availableSpaces: { try? await store.facade.spacesForEditor(accountKey: editorAccount) }
        ) else { return }
        selectedSpace = ready.space
        visibility = ready.visibility
        await restoreDraft()
        if destination.closeRequested { handleClose() }
    }

    private func draftRecovery(_ url: URL) -> some View {
        ContentUnavailableView {
            Label("Couldn’t Open Draft", systemImage: "doc.badge.ellipsis")
        } description: {
            Text(errorMessage ?? String(localized: "Retry to open your draft, or keep a copy of the original file and start a new draft."))
        } actions: {
            Button("Retry") { Task { await restoreDraft() } }
                .buttonStyle(.borderedProminent)
            Button("Start New Draft") {
                do {
                    try MemoDraft.setAside(url)
                    Task { await restoreDraft() }
                } catch {
                    errorMessage = String(localized: "Couldn’t keep a copy. Your original draft is unchanged. Check storage and retry.")
                }
            }
        }
        .background(KubusColors.canvas(for: colorScheme))
    }

    private func restoreDraft(confirmed: Bool = false) async {
        guard !restoringDraft else { return }
        restoringDraft = true
        defer { restoringDraft = false }
        errorMessage = nil
        originalVisibility = visibility
        let key = editingMemo?.id ?? "new:\(selectedSpace?.name ?? "")"
        let url = MemoDraft.file(accountKey: editorAccount, destination: key)
        do {
            var pending = try MemoDraft.read(url)
            var missing: [String] = []
            if let candidate = pending {
                let state = try await store.facade.inspectDraft(
                    accountKey: editorAccount, draftIdentifier: candidate.creationID,
                    resourceIdentifiers: candidate.photos.map(\.id)
                )
                guard !Task.isCancelled, editorAccount == store.currentAccountKey else { return }
                let applied = editingMemo.map {
                    candidate.matchesSavedEdit(content: $0.content, visibility: $0.model.visibility.name,
                                               attached: Set($0.attachments.map(\.id)))
                } ?? false
                if state.submitted || applied {
                    do { try MemoDraft.remove(url) }
                    catch { store.errorBanner = String(localized: "Memo saved. Could not clear the draft.") }
                    pending = nil
                } else {
                    missing = state.unavailablePhotos
                }
            }
            let saved = destination.prepareDraft(pending, confirmed: confirmed)
            unreadableDraft = nil
            if destination.awaitingDraftChoice {
                // Keep autosave and onDisappear away from the personal file until approval.
                if !destination.closeRequested { confirmingPersonalDraft = true }
                return
            }
            draftURL = url
            unavailablePhotos = Set(missing)
            guard let saved else { return }
            if let id = saved.creationID { creationID = id }
            content = saved.content
            photos = saved.photos
            draftConflict = saved.conflicts(with: editingMemo?.content, revision: revision)
            if !draftConflict {
                visibility = availableVisibilities.first { $0.name == saved.visibility } ?? .private_
            }
        } catch {
            draftURL = nil
            unreadableDraft = url
        }
    }

    @discardableResult
    private func persistDraft() -> Bool {
        guard let draftURL, !draftConflict, !isSaving, !restoringDraft else { return false }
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
            let hadPhotos = !photos.isEmpty
            while let photo = photos.last {
                try await store.facade.discardDraftResources(accountKey: editorAccount, resourceIdentifiers: [photo.id])
                photos.removeLast()
                unavailablePhotos.remove(photo.id)
            }
            if let draftURL { try MemoDraft.remove(draftURL) }
            draftURL = nil
            if hadPhotos {
                KubusAttachmentLoader.shared.clearCache()
                await store.loadResources()
            }
            dismiss()
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func handleSubmit() {
        guard !isBusy, unreadableDraft == nil, unavailablePhotos.isEmpty, destination.requestSubmit() else { return }
        Task { await saveMemo() }
    }

    private func handleClose() {
        guard !isBusy, destination.requestExit() else { return }
        if isDirty {
            confirmingClose = true
        } else {
            persistDraft()
            dismiss()
        }
    }

    private func saveMemo() async {
        guard !isBusy, destinationReady, unreadableDraft == nil, editorAccount == store.currentAccountKey else { return }
        guard !content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !attachedFilenames.isEmpty else { return }
        guard persistDraft() else { return }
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
                    original: editing,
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
                    draftIdentifier: creationID,
                    content: content,
                    visibility: visibility,
                    spaceName: selectedSpace?.name,
                    location: nil,
                    resourceIdentifiers: photos.map(\.id)
                )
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
                if editingMemo == nil && store.isRemoteAccount && editorAccount == store.currentAccountKey {
                    do {
                        try await store.facade.rememberSpace(accountKey: editorAccount, space: selectedSpace)
                    } catch {
                        store.errorBanner = String(localized: "Memo saved. Couldn’t remember the selected space.")
                    }
                }
                if sharedMemo == nil { await store.refreshAccountData() }
                dismiss()
            } else {
                errorMessage = result.errorMessage ?? String(localized: "Unable to save memo.")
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
