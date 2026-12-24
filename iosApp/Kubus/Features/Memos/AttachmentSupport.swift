import SwiftUI
import UIKit
import KubusShared

struct KubusAttachmentItem: Identifiable, Hashable {
    let id: String
    let filename: String
    let mimeType: String?
    let uri: String
    let localUri: String?

    var isImage: Bool {
        if let mime = mimeType?.lowercased(), mime.hasPrefix("image/") {
            return true
        }
        let lower = filename.lowercased()
        return lower.hasSuffix(".png")
            || lower.hasSuffix(".jpg")
            || lower.hasSuffix(".jpeg")
            || lower.hasSuffix(".webp")
            || lower.hasSuffix(".heic")
            || lower.hasSuffix(".gif")
    }

    init(resource: ResourceEntity) {
        self.id = resource.identifier
        self.filename = AttachmentFile.displayName(resource.filename, mimeType: resource.mimeType)
        self.mimeType = resource.mimeType
        self.uri = resource.uri
        self.localUri = resource.localUri
    }

    init(resource: Resource) {
        self.id = resource.remoteId
        self.filename = AttachmentFile.displayName(resource.filename, mimeType: resource.mimeType)
        self.mimeType = resource.mimeType
        self.uri = resource.uri
        self.localUri = resource.localUri
    }
}

struct AttachmentSession {
    let accountKey: String
    let host: String?
    let token: String?
}

@MainActor
final class KubusAttachmentLoader {
    static let shared = KubusAttachmentLoader()

    private let imageCache = NSCache<NSString, UIImage>()

    private let client: URLSession

    private init() {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        client = URLSession(configuration: config)
        imageCache.countLimit = 120
        imageCache.totalCostLimit = 64 * 1024 * 1024
    }

    func clearCache() {
        imageCache.removeAllObjects()
    }

    private func resolveURL(for item: KubusAttachmentItem, activeHost: String?) -> URL? {
        if let local = item.localUri, !local.isEmpty {
            let file = local.hasPrefix("/") ? URL(fileURLWithPath: local) : URL(string: local)
            if let file, file.isFileURL, FileManager.default.fileExists(atPath: file.path) {
                return file
            }
        }
        let raw = item.uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let base = activeHost.flatMap { URL(string: $0) }
        guard !raw.isEmpty, let url = URL(string: raw, relativeTo: base)?.absoluteURL,
              ["http", "https"].contains(url.scheme?.lowercased() ?? "") else { return nil }
        return url
    }

    private func effectivePort(for url: URL) -> Int? {
        if let port = url.port { return port }
        switch url.scheme?.lowercased() {
        case "https": return 443
        case "http": return 80
        default: return nil
        }
    }

    func loadData(
        for item: KubusAttachmentItem,
        session: AttachmentSession
    ) async -> Data? {
        guard let url = resolveURL(for: item, activeHost: session.host) else {
            return nil
        }
        if url.isFileURL {
            return try? Data(contentsOf: url)
        }
        // A background sync can put new memos on a feed nobody is looking at. Their files wait.
        while UIApplication.shared.applicationState == .background {
            do { try await Task.sleep(for: .milliseconds(500)) } catch { return nil }
        }
        var request = URLRequest(url: url)
        if let token = session.token, !token.isEmpty,
           let host = session.host, let hostUrl = URL(string: host),
           url.scheme?.lowercased() == hostUrl.scheme?.lowercased(),
           url.host?.lowercased() == hostUrl.host?.lowercased(),
           effectivePort(for: url) == effectivePort(for: hostUrl) {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        do {
            let (data, response) = try await client.data(for: request)
            if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
                return nil
            }
            return data
        } catch {
            return nil
        }
    }

    func loadImage(
        for item: KubusAttachmentItem,
        session: AttachmentSession
    ) async -> UIImage? {
        guard let url = resolveURL(for: item, activeHost: session.host) else { return nil }
        let cacheKey = [session.accountKey, item.id, url.absoluteString].joined(separator: "\u{0}") as NSString
        if let cached = imageCache.object(forKey: cacheKey) {
            return cached
        }
        guard let data = await loadData(for: item, session: session),
              let image = UIImage(data: data) else {
            return nil
        }
        guard !Task.isCancelled else { return nil }
        if let bitmap = image.cgImage {
            imageCache.setObject(image, forKey: cacheKey, cost: bitmap.bytesPerRow * bitmap.height)
        }
        return image
    }

    /// A preview and its share file use the same original bytes, including HEIC and animated images.
    fileprivate func preview(for item: KubusAttachmentItem, session: AttachmentSession) async -> AttachmentPreview {
        guard let url = resolveURL(for: item, activeHost: session.host) else {
            return AttachmentPreview(failure: "This attachment is unavailable.")
        }
        if url.isFileURL {
            guard FileManager.default.isReadableFile(atPath: url.path) else {
                return AttachmentPreview(failure: "This attachment is unavailable.")
            }
            let image = item.isImage ? await loadImage(for: item, session: session) : nil
            return AttachmentPreview(image: image, file: url)
        }
        guard let data = await loadData(for: item, session: session), !Task.isCancelled else {
            return AttachmentPreview(failure: "Couldn’t download the attachment.")
        }
        let image = item.isImage ? UIImage(data: data) : nil
        do {
            let file = try AttachmentFile.writeTemporaryCopy(data, named: item.filename)
            return AttachmentPreview(image: image, file: file, temporary: true)
        } catch {
            return AttachmentPreview(image: image, failure: "Couldn’t prepare the file for sharing. Check available storage.")
        }
    }
}

private struct AttachmentPreview {
    var image: UIImage?
    var file: URL?
    var temporary = false
    var failure: LocalizedStringKey?

    func removeTemporaryFile() {
        if temporary, let file { try? FileManager.default.removeItem(at: file) }
    }
}

struct MemoAttachmentsView: View {
    @Environment(\.colorScheme) private var colorScheme
    let items: [KubusAttachmentItem]
    let session: AttachmentSession
    var onSelect: ((KubusAttachmentItem) -> Void)? = nil

    private var imageItems: [KubusAttachmentItem] {
        items.filter { $0.isImage }
    }

    private var fileItems: [KubusAttachmentItem] {
        items.filter { !$0.isImage }
    }

    var body: some View {
        if !items.isEmpty {
            VStack(alignment: .leading, spacing: KubusSpacing.sm) {
                if imageItems.count == 1, let single = imageItems.first {
                    interactiveWrapper(for: single) {
                        AttachmentThumbnail(
                            item: single,
                            session: session,
                            height: 210
                        )
                    }
                } else if imageItems.count > 1 {
                    LazyVGrid(
                        columns: [
                            GridItem(.flexible(), spacing: KubusSpacing.sm),
                            GridItem(.flexible(), spacing: KubusSpacing.sm),
                        ],
                        spacing: KubusSpacing.sm
                    ) {
                        ForEach(imageItems) { item in
                            interactiveWrapper(for: item) {
                                AttachmentThumbnail(
                                    item: item,
                                    session: session,
                                    height: 132
                                )
                            }
                        }
                    }
                }

                if !fileItems.isEmpty {
                    VStack(alignment: .leading, spacing: KubusSpacing.xs) {
                        ForEach(fileItems) { item in
                            interactiveWrapper(for: item) {
                                HStack(spacing: KubusSpacing.sm) {
                                    Image(systemName: "doc.fill")
                                        .font(.caption)
                                        .foregroundStyle(KubusColors.primary(for: colorScheme))
                                    Text(item.filename)
                                        .font(.system(.caption, design: .monospaced, weight: .medium))
                                        .foregroundStyle(KubusColors.ink(for: colorScheme))
                                        .lineLimit(1)
                                    Spacer(minLength: 4)
                                    if onSelect != nil {
                                        Image(systemName: "arrow.up.right")
                                            .font(.caption2)
                                            .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                                    }
                                }
                                .padding(.horizontal, KubusSpacing.md)
                                .padding(.vertical, KubusSpacing.sm)
                                .background(KubusColors.cardSurfaceElevated(for: colorScheme))
                                .clipShape(RoundedRectangle(cornerRadius: KubusRadius.standard))
                            }
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func interactiveWrapper<Content: View>(
        for item: KubusAttachmentItem,
        @ViewBuilder content: () -> Content
    ) -> some View {
        if let onSelect {
            Button {
                onSelect(item)
            } label: {
                content()
            }
            .buttonStyle(.plain)
        } else {
            content()
        }
    }
}

struct AttachmentThumbnail: View {
    @Environment(\.colorScheme) private var colorScheme
    let item: KubusAttachmentItem
    let session: AttachmentSession
    let height: CGFloat

    @State private var loadedImage: UIImage? = nil
    @State private var isLoading: Bool = true

    var body: some View {
        ZStack {
            if let loadedImage {
                Image(uiImage: loadedImage)
                    .resizable()
                    .scaledToFill()
                    .frame(maxWidth: .infinity, minHeight: height, maxHeight: height)
                    .clipped()
            } else {
                VStack(spacing: KubusSpacing.xs) {
                    if isLoading && item.isImage {
                        ProgressView()
                            .controlSize(.small)
                    } else {
                        Image(systemName: item.isImage ? "photo" : "doc")
                            .font(.title2)
                            .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                    }
                    Text(item.filename)
                        .font(.system(.caption2, design: .monospaced))
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(KubusColors.secondaryInk(for: colorScheme))
                        .padding(.horizontal, 6)
                }
                .frame(maxWidth: .infinity, minHeight: height, maxHeight: height)
                .background(KubusColors.cardSurfaceElevated(for: colorScheme))
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.md))
        .task(id: item) {
            loadedImage = nil
            guard item.isImage else {
                isLoading = false
                return
            }
            isLoading = true
            loadedImage = await KubusAttachmentLoader.shared.loadImage(
                for: item,
                session: session
            )
            isLoading = false
        }
    }
}

struct AttachmentLightboxView: View {
    @Environment(\.dismiss) private var dismiss

    let item: KubusAttachmentItem
    let session: AttachmentSession

    @State private var preview = AttachmentPreview()
    private struct Request: Equatable {
        let item: KubusAttachmentItem
        let attempt: Int
    }
    @State private var attempt = 0
    private var loadedImage: UIImage? { preview.image }
    private var shareFileURL: URL? { preview.file }
    @State private var isLoading: Bool = true
    @State private var scale: CGFloat = 1.0
    @State private var lastScale: CGFloat = 1.0
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()

            if item.isImage {
                if let loadedImage {
                    Image(uiImage: loadedImage)
                        .resizable()
                        .scaledToFit()
                        .scaleEffect(scale)
                        .offset(offset)
                        .gesture(
                            MagnifyGesture()
                                .onChanged { value in
                                    let proposed = lastScale * value.magnification
                                    scale = min(max(proposed, 1.0), 4.0)
                                }
                                .onEnded { _ in
                                    lastScale = scale
                                    if scale <= 1.02 {
                                        withAnimation(KubusMotion.supportControl) {
                                            scale = 1.0
                                            lastScale = 1.0
                                            offset = .zero
                                            lastOffset = .zero
                                        }
                                    }
                                }
                        )
                        .simultaneousGesture(
                            DragGesture()
                                .onChanged { value in
                                    if scale > 1.02 {
                                        offset = CGSize(
                                            width: lastOffset.width + value.translation.width,
                                            height: lastOffset.height + value.translation.height
                                        )
                                    }
                                }
                                .onEnded { value in
                                    if scale > 1.02 {
                                        lastOffset = offset
                                    } else if value.translation.height > 110 {
                                        dismiss()
                                    }
                                }
                        )
                        .onTapGesture(count: 2) {
                            withAnimation(KubusMotion.heroChrome) {
                                if scale > 1.2 {
                                    scale = 1.0
                                    lastScale = 1.0
                                    offset = .zero
                                    lastOffset = .zero
                                } else {
                                    scale = 2.5
                                    lastScale = 2.5
                                }
                            }
                        }
                } else if isLoading {
                    ProgressView()
                        .tint(.white)
                } else {
                    ContentUnavailableView(
                        String(localized: "Unable to Load Image"),
                        systemImage: "photo.badge.exclamationmark",
                        description: Text(item.filename)
                    )
                    .foregroundStyle(.white)
                }
            } else {
                VStack(spacing: KubusSpacing.md) {
                    Image(systemName: "doc.fill")
                        .font(.system(size: 48))
                        .foregroundStyle(KubusColors.neonLime)
                    Text(item.filename)
                        .font(.system(.headline, design: .monospaced))
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                    if let mime = item.mimeType, !mime.isEmpty {
                        Text(mime)
                            .font(.system(.caption, design: .monospaced))
                            .foregroundStyle(.white.opacity(0.7))
                    }
                    if let shareFileURL {
                        ShareLink(item: shareFileURL) {
                            Label("Open or Share File", systemImage: "square.and.arrow.up")
                                .font(.system(.subheadline, design: .monospaced, weight: .bold))
                                .foregroundStyle(KubusColors.onNeonLime)
                                .padding(.horizontal, 18)
                                .padding(.vertical, 12)
                        }
                        .buttonStyle(.glassProminent)
                        .tint(KubusColors.neonLime)
                        .padding(.top, KubusSpacing.sm)
                    } else if isLoading {
                        ProgressView()
                            .tint(.white)
                    }
                }
                .padding(KubusSpacing.xl)
            }
        }
        .overlay(alignment: .top) {
            HStack(spacing: KubusSpacing.md) {
                Text(item.filename)
                    .font(.system(.caption, design: .monospaced, weight: .semibold))
                    .foregroundStyle(.white)
                    .lineLimit(1)

                Spacer()

                if let shareFileURL {
                    ShareLink(item: shareFileURL) {
                        Image(systemName: "square.and.arrow.up")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: 40, height: 40)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                }

                Button {
                    dismiss()
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundStyle(.white)
                        .frame(width: 40, height: 40)
                }
                .glassEffect(.regular.interactive(), in: .circle)
                .accessibilityLabel("Close")
            }
            .padding(.horizontal, KubusSpacing.lg)
            .padding(.top, KubusSpacing.sm)
        }
        .safeAreaInset(edge: .bottom) {
            if let failure = preview.failure, !isLoading {
                VStack(spacing: KubusSpacing.sm) {
                    Text(failure)
                        .font(.subheadline)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.white)
                    Button("Retry") { attempt += 1 }
                        .buttonStyle(.borderedProminent)
                        .tint(KubusColors.neonLime)
                        .foregroundStyle(KubusColors.onNeonLime)
                        .controlSize(.large)
                }
                .padding()
            }
        }
        .task(id: Request(item: item, attempt: attempt)) {
            preview.removeTemporaryFile()
            preview = AttachmentPreview()
            isLoading = true
            let result = await KubusAttachmentLoader.shared.preview(for: item, session: session)
            guard !Task.isCancelled else {
                result.removeTemporaryFile()
                return
            }
            preview = result
            isLoading = false
        }
        .onDisappear { preview.removeTemporaryFile() }
    }
}
