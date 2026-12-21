import SwiftUI
import PhotosUI
import KubusShared

struct MemoEditorSheet: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.dismiss) private var dismiss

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
    @State private var attachedResourceIds: [String] = []
    @State private var attachedFilenames: [String] = []

    private var availableVisibilities: [MemoVisibility] {
        if selectedSpace != nil {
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
                // Destination & mode bar
                HStack(spacing: KubusSpacing.sm) {
                    if store.isRemoteAccount && !store.spaces.isEmpty {
                        Menu {
                            Button("Personal") {
                                selectedSpace = nil
                                if visibility == .space { visibility = .private_ }
                            }
                            ForEach(store.spaces, id: \.name) { space in
                                Button(space.title) {
                                    selectedSpace = space
                                    visibility = .space
                                }
                            }
                        } label: {
                            Label(selectedSpace?.title ?? "Personal", systemImage: selectedSpace == nil ? "person" : "person.2")
                                .font(.system(.caption, design: .monospaced, weight: .bold))
                                .foregroundStyle(KubusColors.onGlassTintPrimary(for: colorScheme))
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                        }
                        .glassEffect(.regular.tint(KubusColors.glassTintPrimary(for: colorScheme)).interactive(), in: .capsule)
                        .disabled(!destinationReady || sharedMemo != nil)
                    }

                    Menu {
                        ForEach(availableVisibilities, id: \.name) { vis in
                            Button(vis.name) { visibility = vis }
                        }
                    } label: {
                        Label(visibility.name, systemImage: "lock.open")
                            .font(.system(.caption, design: .monospaced, weight: .semibold))
                            .foregroundStyle(KubusColors.ink(for: colorScheme))
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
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

                if !attachedFilenames.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: KubusSpacing.sm) {
                            ForEach(attachedFilenames, id: \.self) { name in
                                KubusStatusBadge(
                                    text: name,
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
                    MarkdownToolbar(editor: markdownEditor, allowsPhotos: sharedMemo == nil, photo: $selectedPhotoItem)
                        .padding(.horizontal, KubusSpacing.lg)
                        .padding(.bottom, KubusSpacing.sm)
                }
            }
            .padding(.top, KubusSpacing.md)
            .background(KubusColors.canvas(for: colorScheme))
            .navigationTitle(editingMemo == nil ? "New Memo" : "Edit Memo")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { handleClose() }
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
                    .disabled(isSaving || !destinationReady || (content.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && attachedResourceIds.isEmpty))
                }
            }
            .task {
                await initializeEditor()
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
            selectedSpace = store.spaces.first { $0.name == editing.spaceName }
            switch editing {
            case .own(let memo):
                visibility = memo.visibility
            case .other(let memo):
                visibility = memo.visibility
                attachedFilenames = memo.parsedResources.map(\.filename)
            }
            destinationReady = true
            return
        }

        // Enforce verify-memo-destination invariant via :shared's MemoDestinationStateMachine.
        let defaultVis = store.currentAccount?.toUser().defaultVisibility ?? .private_
        let machine = MemoDestinationStateMachine(accountDefaultVisibility: defaultVis)
        stateMachine = machine

        let accountKey = store.currentAccountKey
        let remembered: MemoSpace?
        let available: [MemoSpace]?
        if store.isRemoteAccount {
            remembered = try? await store.facade.rememberedSpace(accountKey: accountKey)
            if remembered != nil {
                available = try? await store.facade.spacesForEditor(accountKey: accountKey)
            } else {
                available = store.spaces
            }
        } else {
            remembered = nil
            available = nil
        }

        let queued = machine.resolve(rememberedSpace: remembered, availableSpaces: available)
        if let ready = machine.state as? MemoDestinationStateReady {
            selectedSpace = ready.space
            visibility = ready.visibility
        }
        destinationReady = true

        switch queued {
        case .submit:
            await saveMemo()
        case .exit:
            dismiss()
        default:
            break
        }
    }

    private func handleSubmit() {
        if let machine = stateMachine, !machine.requestSubmit() {
            return
        }
        Task { await saveMemo() }
    }

    private func handleClose() {
        if let machine = stateMachine, !machine.requestExit() {
            return
        }
        dismiss()
    }

    private func saveMemo() async {
        guard !isSaving else { return }
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !attachedResourceIds.isEmpty else {
            dismiss()
            return
        }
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
                    identifier: editing.identifier,
                    content: content,
                    visibility: visibility,
                    pinned: nil,
                    spaceName: selectedSpace?.name,
                    locationChanged: false,
                    location: nil
                )
            case nil:
                result = try await store.facade.createMemo(
                    content: content,
                    visibility: visibility,
                    spaceName: selectedSpace?.name,
                    location: nil,
                    resourceIdentifiers: attachedResourceIds
                )
                if result.success && store.isRemoteAccount {
                    try? await store.facade.rememberSpace(
                        accountKey: store.currentAccountKey,
                        space: selectedSpace
                    )
                }
            }
            if result.success {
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
        guard let data = try? await item.loadTransferable(type: Data.self) else { return }
        let filename = "photo_\(UUID().uuidString.prefix(8)).jpg"
        let tempUrl = FileManager.default.temporaryDirectory.appendingPathComponent(filename)
        do {
            try data.write(to: tempUrl)
            if let resource = try await store.facade.createResourceFromFile(
                filename: filename,
                mimeType: "image/jpeg",
                fileUrlString: tempUrl.absoluteString
            ) {
                attachedResourceIds.append(resource.identifier)
                attachedFilenames.append(resource.filename)
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }
}
