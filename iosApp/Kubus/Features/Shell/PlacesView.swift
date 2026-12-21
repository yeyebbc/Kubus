import SwiftUI
import MapKit
import KubusShared

struct LocatedMemo: Identifiable {
    let entry: SpaceFeedItem
    let location: MemoLocation

    var id: String { entry.id }
    var coordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: location.latitude, longitude: location.longitude)
    }
    var name: String {
        location.placeholder.isEmpty ? formatTimestamp(entry.epochMillis) : location.placeholder
    }
    var photo: KubusAttachmentItem? {
        entry.attachments.first(where: \.isImage)
    }

    init?(_ item: SpaceFeedItem) {
        let point: MemoLocation?
        switch item {
        case .own(let memo): point = memo.location
        case .other(let memo): point = memo.location
        }
        guard let point, (-90...90).contains(point.latitude), (-180...180).contains(point.longitude) else {
            return nil
        }
        entry = item
        location = point
    }
}

struct PlacesPreview: View {
    let places: [LocatedMemo]

    var body: some View {
        Map(interactionModes: []) {
            ForEach(places) { place in
                Marker(place.name, coordinate: place.coordinate).tint(KubusColors.electricCobalt)
            }
        }
        .mapControlVisibility(.hidden)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
        .frame(height: 144)
        .overlay(alignment: .topLeading) {
            Label("\(places.count) Places", systemImage: "mappin.and.ellipse")
                .font(.headline)
                .padding(10)
                .background(.regularMaterial, in: Capsule())
                .padding(12)
        }
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.lg))
        .contentShape(Rectangle())
        .accessibilityLabel("Places")
    }
}

struct PlacesView: View {
    let store: KubusAppStore
    @State private var camera: MapCameraPosition = .automatic
    @State private var satellite = false
    @State private var selected: String?

    var body: some View {
        let places = store.libraryItems.compactMap(LocatedMemo.init)
            .sorted { $0.entry.epochMillis > $1.entry.epochMillis }
        Group {
            if places.isEmpty {
                ContentUnavailableView("No Locations", systemImage: "map",
                    description: Text("Memos with a location will appear here."))
            } else {
                Map(position: $camera, selection: $selected) {
                    ForEach(places) { place in
                        Marker(place.name, coordinate: place.coordinate)
                            .tint(KubusColors.electricCobalt)
                            .tag(place.id)
                    }
                }
                .mapStyle(satellite ? .hybrid : .standard)
                .safeAreaInset(edge: .bottom) { tray(places) }
                .toolbar {
                    ToolbarItemGroup(placement: .topBarTrailing) {
                        Button("Show All", systemImage: "scope") {
                            selected = nil
                            camera = .automatic
                        }
                        Button("Map Style", systemImage: "map") { satellite.toggle() }
                    }
                }
            }
        }
        .navigationTitle("Places")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func tray(_ places: [LocatedMemo]) -> some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(places) { place in
                        VStack(alignment: .leading, spacing: 4) {
                            Button {
                                selected = place.id
                                camera = .region(MKCoordinateRegion(center: place.coordinate,
                                    latitudinalMeters: 1800, longitudinalMeters: 1800))
                            } label: {
                                if let photo = place.photo {
                                    AttachmentThumbnail(item: photo, accessToken: store.activeAccessToken,
                                        activeHost: store.activeHost, height: 96)
                                        .frame(width: 196, height: 96).clipped()
                                } else {
                                    MemoMarkdown(content: store.facade.previewContent(markdown: place.entry.content).text,
                                                 host: store.activeHost, selectable: false)
                                        .frame(width: 196, height: 96, alignment: .topLeading)
                                        .clipped()
                                        .allowsHitTesting(false)
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(place.name)
                            NavigationLink {
                                MemoDetailView(store: store, original: place.entry)
                            } label: {
                                HStack {
                                    Text(place.name).lineLimit(1)
                                    Spacer()
                                    Image(systemName: "chevron.right")
                                }
                                .font(.subheadline.weight(.medium))
                                .frame(width: 196, height: 44)
                            }
                        }
                        .padding(10)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: KubusRadius.lg))
                        .overlay {
                            if selected == place.id {
                                RoundedRectangle(cornerRadius: KubusRadius.lg)
                                    .strokeBorder(KubusColors.adaptivePrimary, lineWidth: 2)
                            }
                        }
                        .id(place.id)
                    }
                }
                .padding(12)
            }
            .onChange(of: selected) { _, id in
                if let id { proxy.scrollTo(id, anchor: .center) }
            }
        }
    }
}
