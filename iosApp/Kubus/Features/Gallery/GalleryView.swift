import SwiftUI
import KubusShared

struct GalleryView: View {
    @Environment(\.colorScheme) private var colorScheme
    let store: KubusAppStore

    @State private var selectedAttachment: KubusAttachmentItem? = nil

    private let columns = [
        GridItem(.adaptive(minimum: 110), spacing: KubusSpacing.sm)
    ]

    var body: some View {
        VStack(spacing: KubusSpacing.sm) {
            if store.resourcesRefresh.failed {
                RetryRow(message: "Couldn’t load attachments.", refresh: store.resourcesRefresh) {
                    await store.loadResources()
                }
                .padding(.horizontal, KubusSpacing.lg)
            }
            if store.resources.isEmpty && store.resourcesRefresh.failed {
                Spacer()
            } else if store.resources.isEmpty && store.resourcesRefresh.isLoading {
                ProgressView()
            } else if store.resources.isEmpty {
                ContentUnavailableView(
                    "No Attachments",
                    systemImage: "photo.on.rectangle.angled",
                    description: Text("Images and files attached to your memos will appear here.")
                )
            } else {
                ScrollView {
                    LazyVGrid(columns: columns, spacing: KubusSpacing.sm) {
                        ForEach(store.resources, id: \.identifier) { resource in
                            let item = KubusAttachmentItem(resource: resource)
                            Button {
                                selectedAttachment = item
                            } label: {
                                AttachmentThumbnail(
                                    item: item,
                                    session: store.attachmentSession,
                                    height: 120
                                )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(KubusSpacing.lg)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(KubusColors.canvas(for: colorScheme))
        .navigationTitle("Gallery")
        .refreshable {
            await store.loadResources()
        }
        .fullScreenCover(item: $selectedAttachment) { item in
            AttachmentLightboxView(
                item: item,
                session: store.attachmentSession
            )
        }
    }
}
