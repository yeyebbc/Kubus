import SwiftUI
import KubusShared

struct MemoCard<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    let item: SpaceFeedItem
    var hasMenu = false
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VStack(alignment: .leading, spacing: KubusSpacing.sm) {
                content()
            }
            .padding(KubusSpacing.lg)
            .frame(maxWidth: .infinity, alignment: .leading)
            Divider()
            Text(formatTimestamp(item.epochMillis))
                .font(.caption)
                .foregroundStyle(.secondary)
                .padding(.leading, KubusSpacing.lg)
                .padding(.trailing, hasMenu ? 48 : KubusSpacing.lg)
                .frame(minHeight: 44)
        }
        .background(KubusColors.cardSurface(for: colorScheme))
        .clipShape(RoundedRectangle(cornerRadius: KubusRadius.lg))
    }
}

struct MemoPreviewContent: View {
    @Environment(\.colorScheme) private var colorScheme
    let store: KubusAppStore
    let item: SpaceFeedItem

    var body: some View {
        HStack(spacing: KubusSpacing.sm) {
            if item.pinned { MemoPinnedBadge() }
            if case .own(let memo) = item, memo.archived {
                KubusStatusBadge(text: String(localized: "ARCHIVED"),
                    background: KubusColors.cardSurfaceElevated(for: colorScheme),
                    foreground: KubusColors.secondaryInk(for: colorScheme))
            }
            if case .other(let memo) = item, let author = memo.creatorName, !author.isEmpty {
                Text(author)
                    .font(.system(.caption, design: .monospaced, weight: .bold))
                    .foregroundStyle(KubusColors.primary(for: colorScheme))
            }
        }
        SavedMemoMarkdown(store: store, item: item, preview: true)
            .font(.subheadline)
        if let place = LocatedMemo(item) {
            MemoLocationPreview(place: place)
        }
    }
}

struct MemoLocationPreview: View {
    let place: LocatedMemo
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false

    var body: some View {
        let address = place.address
        let line = address.components(separatedBy: .newlines).joined(separator: " ")
        ViewThatFits(in: .horizontal) {
            Label(line, systemImage: "mappin.and.ellipse").fixedSize()
            Button {
                withAnimation(reduceMotion ? nil : .smooth(duration: expanded ? 0.22 : 0.32)) {
                    expanded.toggle()
                }
            } label: {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Image(systemName: "mappin.and.ellipse")
                    ZStack(alignment: .topLeading) {
                        if expanded {
                            Text(address)
                                .fixedSize(horizontal: false, vertical: true)
                                .transition(fade)
                        } else {
                            clippedLine(line)
                                .transition(fade)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .clipped()
                }
                .multilineTextAlignment(.leading)
                .padding(.vertical, 14)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.vertical, -8)
            .accessibilityLabel(Text(address))
            .accessibilityHint(expanded ? Text("Collapse location") : Text("Expand location"))
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
    }

    private var fade: AnyTransition {
        .opacity.animation(.easeInOut(duration: reduceMotion ? 0.12 : 0.18))
    }

    private func clippedLine(_ line: String) -> some View {
        // The overlay keeps the intrinsic text width so SwiftUI never inserts an ellipsis.
        Text(" ")
            .frame(maxWidth: .infinity, alignment: .leading)
            .overlay(alignment: .leading) { Text(line).fixedSize() }
            .clipped()
            .mask {
                HStack(spacing: 0) {
                    Rectangle()
                    LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: 32)
                }
            }
    }
}
