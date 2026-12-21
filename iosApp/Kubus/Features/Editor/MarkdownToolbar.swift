import SwiftUI
import PhotosUI
import KubusShared

struct MarkdownToolbar: View {
    let editor: MarkdownEditor
    let allowsPhotos: Bool
    @Binding var photo: PhotosPickerItem?

    @State private var pickingPhoto = false

    var body: some View {
        GlassEffectContainer(spacing: 8) {
            HStack(spacing: 8) {
                HStack(spacing: 0) {
                    Menu {
                        Section {
                            Button("Heading 1", systemImage: "textformat.size.larger") { editor.format(.headingOne) }
                            Button("Heading 2", systemImage: "textformat.size") { editor.format(.headingTwo) }
                            Button("Heading 3", systemImage: "textformat.size.smaller") { editor.format(.headingThree) }
                        }
                        Section {
                            Button("Bold", systemImage: "bold") { editor.format(.bold) }
                                .keyboardShortcut("b")
                            Button("Italic", systemImage: "italic") { editor.format(.italic) }
                                .keyboardShortcut("i")
                            Button("Strikethrough", systemImage: "strikethrough") { editor.format(.strike) }
                            Button("Inline Code", systemImage: "chevron.left.forwardslash.chevron.right") { editor.format(.code) }
                        }
                    } label: { icon("Formatting", "textformat") }
                    Button { editor.format(.checklist) } label: { icon("Checklist", "checklist") }
                        .keyboardShortcut("l", modifiers: [.command, .shift])
                    Menu {
                        Button("Bulleted List", systemImage: "list.bullet") { editor.format(.bullet) }
                        Button("Numbered List", systemImage: "list.number") { editor.format(.numbered) }
                        Button("Quote", systemImage: "text.quote") { editor.format(.quote) }
                        Divider()
                        Button("Indent", systemImage: "increase.indent") { editor.format(.indent) }
                            .keyboardShortcut("]")
                        Button("Outdent", systemImage: "decrease.indent") { editor.format(.outdent) }
                            .keyboardShortcut("[")
                    } label: { icon("Lists and Indentation", "list.bullet") }
                    Menu {
                        Button("Link", systemImage: "link") { editor.format(.link) }
                            .keyboardShortcut("k")
                        Button("Table", systemImage: "tablecells") { editor.format(.table) }
                        Button("Code Block", systemImage: "curlybraces") { editor.format(.codeBlock) }
                        if allowsPhotos {
                            Divider()
                            Button("Attach Image", systemImage: "photo.badge.plus") { pickingPhoto = true }
                        }
                    } label: { icon("Insert", "plus.circle") }
                }
                .padding(.horizontal, 4)
                .glassEffect(.regular, in: .capsule)

                Spacer(minLength: 0)
                Button { editor.view?.resignFirstResponder() } label: {
                    icon("Hide Keyboard", "keyboard.chevron.compact.down")
                }
                .glassEffect(.regular.interactive(), in: .circle)
            }
            .font(.body.weight(.medium))
            .buttonStyle(.plain)
        }
        .photosPicker(isPresented: $pickingPhoto, selection: $photo, matching: .images)
    }

    private func icon(_ title: LocalizedStringKey, _ symbol: String) -> some View {
        Label(title, systemImage: symbol)
            .labelStyle(.iconOnly)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
    }
}
