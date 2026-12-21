import SwiftUI
import Textual
import KubusShared

/// The same renderer is used for saved notes, read-only comments and unsaved previews.
struct MemoMarkdown: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let content: String
    let host: String?
    var selectable = true
    var onToggle: ((Int32) -> Void)?

    var body: some View {
        let sections = MarkdownChecklist.shared.sections(source: content)
        VStack(alignment: .leading, spacing: 4) {
            ForEach(sections.indices, id: \.self) { index in
                let section = sections[index]
                if section.taskOffset >= 0 {
                    HStack(alignment: .top, spacing: 0) {
                        taskMarker(section)
                        block(section.text)
                            .padding(.top, 11)
                            .foregroundStyle(section.checked ? KubusColors.secondaryInk(for: colorScheme) : KubusColors.ink(for: colorScheme))
                    }
                    .padding(.leading, CGFloat(min(section.indent, 10)) * 8)
                } else {
                    block(section.text)
                }
            }
        }
        .foregroundStyle(KubusColors.ink(for: colorScheme))
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func block(_ text: String) -> some View {
        let baseURL = host.flatMap { URL(string: $0)?.appendingPathComponent("") }
        let markdown = StructuredText(markdown: text, baseURL: baseURL, syntaxExtensions: [.math])
        return Group {
            if selectable {
                markdown.textual.textSelection(.enabled)
            } else {
                // Let the card handle preview taps. Task markers remain separate hit targets.
                markdown.textual.textSelection(.disabled)
                    .allowsHitTesting(false)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private func taskMarker(_ section: MarkdownSection) -> some View {
        let marker = Image(systemName: section.checked ? "checkmark.circle.fill" : "circle")
            .font(.title3)
            .foregroundStyle(section.checked ? KubusColors.adaptivePrimary : Color.secondary)
            .contentTransition(.symbolEffect(.replace))
            .animation(reduceMotion ? nil : KubusMotion.supportControl, value: section.checked)
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
            .accessibilityLabel(section.text)
            .accessibilityValue(section.checked ? Text("Completed") : Text("Not Completed"))
        if let onToggle {
            marker
                .onTapGesture { onToggle(section.taskOffset) }
                .accessibilityAddTraits(.isButton)
                .accessibilityAction { onToggle(section.taskOffset) }
        } else {
            marker
        }
    }
}

struct SavedMemoMarkdown: View {
    let store: KubusAppStore
    let item: SpaceFeedItem
    var preview = false
    @State private var saving = false
    @State private var failure: String?

    private var toggleAction: ((Int32) -> Void)? {
        guard store.capabilities(for: item)?.canToggleCheckboxes == true else { return nil }
        return { offset in toggle(offset) }
    }

    var body: some View {
        let source = preview ? store.facade.previewContent(markdown: item.content).text : item.content
        MemoMarkdown(content: source, host: store.activeHost, selectable: !preview, onToggle: toggleAction)
            .alert("Unable to update task", isPresented: Binding(
                get: { failure != nil }, set: { if !$0 { failure = nil } }
            )) {} message: { Text(failure ?? "") }
    }

    private func toggle(_ offset: Int32) {
        guard !saving else { return }
        saving = true
        Task {
            defer { saving = false }
            do {
                let result: IosSimpleResult
                switch item {
                case .own(let memo):
                    result = try await store.facade.toggleMemoTask(original: memo, offset: offset)
                case .other(let memo):
                    result = try await store.facade.toggleSpaceTask(original: memo, offset: offset)
                }
                if !result.success {
                    failure = result.errorMessage ?? String(localized: "Refresh the memo and try again.")
                }
            } catch {
                failure = error.localizedDescription
            }
        }
    }
}
