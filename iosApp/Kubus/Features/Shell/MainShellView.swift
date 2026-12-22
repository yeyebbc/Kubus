import SwiftUI
import KubusShared

struct MainShellView: View {
    private enum Page: Hashable { case feed, insights, places, gallery, settings, search }

    let store: KubusAppStore
    @Environment(\.colorScheme) private var scheme
    @State private var path: [Page] = [.feed]

    var body: some View {
        NavigationStack(path: $path) {
            library
                .navigationTitle("Kubus")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            Button("Search", systemImage: "magnifyingglass") { path.append(.search) }
                            if store.isRemoteAccount {
                                Button("Sync Now", systemImage: "arrow.clockwise") {
                                    Task { await store.sync() }
                                }
                                .disabled(store.syncStatus.syncing)
                            }
                        } label: {
                            Label("More", systemImage: "ellipsis")
                        }
                    }
                }
                .navigationDestination(for: Page.self) { page in
                    switch page {
                    case .feed:
                        if store.isRestoringFeed {
                            ProgressView()
                        } else {
                            MemosFeedView(store: store)
                        }
                    case .insights: InsightsView(store: store)
                    case .places: PlacesView(store: store)
                    case .gallery: GalleryView(store: store)
                    case .settings: MeView(store: store)
                    case .search: SearchView(store: store)
                    }
                }
        }
        .task(id: store.memoRevision) { await store.updateActivity() }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in
            Task { await store.updateActivity() }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if let message = store.visibleError {
                errorCard(message)
                    .padding(.horizontal, KubusSpacing.lg)
            }
        }
    }

    private func errorCard(_ message: String) -> some View {
        HStack(spacing: KubusSpacing.sm) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(KubusColors.error(for: scheme))
            Text(message)
                .font(.footnote)
                .foregroundStyle(KubusColors.ink(for: scheme))
            Spacer()
            Button {
                store.dismissError()
            } label: {
                Image(systemName: "xmark")
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel("Dismiss message")
        }
        .padding(.leading, KubusSpacing.md)
        .padding(.vertical, KubusSpacing.xs)
        .background(KubusColors.cardSurface(for: scheme))
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
    }

    private var library: some View {
        let items = store.libraryItems
        let counts = Dictionary(grouping: items, by: { $0.spaceName }).mapValues(\.count)
        let places = items.compactMap(LocatedMemo.init)
        return List {
            Section {
                Button { path.append(.insights) } label: {
                    InsightsPreview(store: store)
                }
                Button { path.append(.places) } label: {
                    PlacesPreview(places: places)
                }
            }
            .buttonStyle(.plain)
            .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 16, trailing: 0))
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)

            Section("Spaces") {
                spaceRow(nil, count: counts["", default: 0])
                ForEach(store.spaces, id: \.name) { space in
                    spaceRow(space, count: counts[space.name, default: 0])
                }
                if store.spacesRefresh.failed {
                    RetryRow(message: "Couldn’t load spaces.", refresh: store.spacesRefresh) {
                        await store.loadSpaces()
                    }
                } else if store.spacesRefresh.isLoading && store.spaces.isEmpty {
                    ProgressView()
                }
            }
            Section {
                NavigationLink(value: Page.gallery) {
                    Label("Gallery", systemImage: "photo.on.rectangle.angled")
                }
            }
            Section {
                NavigationLink(value: Page.settings) {
                    Label("Settings", systemImage: "gearshape")
                }
            }
        }
        .listSectionSpacing(16)
        .scrollContentBackground(.hidden)
        .background(KubusColors.canvas(for: scheme))
        .refreshable { await store.sync() }
    }

    private func spaceRow(_ space: MemoSpace?, count: Int) -> some View {
        Button {
            store.selectSpace(space)
            path.append(.feed)
        } label: {
            HStack {
                Label {
                    Text(space?.title ?? String(localized: "Personal"))
                        .foregroundStyle(.primary)
                } icon: {
                    Image(systemName: space == nil ? "person.fill" : "person.2.fill")
                        .foregroundStyle(KubusColors.adaptivePrimary)
                }
                Spacer()
                Text(count, format: .number).foregroundStyle(.secondary)
                Image(systemName: "chevron.right")
                    .font(.footnote.bold())
                    .foregroundStyle(.tertiary)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
