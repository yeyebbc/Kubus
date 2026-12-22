import SwiftUI
import UIKit
import KubusShared

/// Keep UIKit's UTF-16 selection across the Write / Preview switch.
@MainActor
final class MarkdownEditor: NSObject, UITextViewDelegate {
    weak var view: UITextView?
    var onChange: ((String) -> Void)?
    private var selection = NSRange(location: 0, length: 0)
    private var applying = false

    func display(_ text: String, in view: UITextView) {
        guard view.markedTextRange == nil, view.text != text else { return }
        let range = selection
        view.text = text
        let start = min(range.location, text.utf16.count)
        view.selectedRange = NSRange(location: start, length: min(range.length, text.utf16.count - start))
    }

    func textViewDidChange(_ textView: UITextView) {
        if !applying { onChange?(textView.text) }
    }

    func textViewDidChangeSelection(_ textView: UITextView) {
        selection = textView.selectedRange
    }

    func textView(_ textView: UITextView, shouldChangeTextIn range: NSRange, replacementText text: String) -> Bool {
        guard !applying, textView.markedTextRange == nil else { return true }
        let edit: MarkdownEdit?
        if text == "\n" {
            edit = MarkdownEditing.shared.newline(source: textView.text, start: Int32(range.location), end: Int32(NSMaxRange(range)))
        } else if text.isEmpty, range.length == 1, textView.selectedRange.length == 0,
                  NSMaxRange(range) == textView.selectedRange.location {
            edit = MarkdownEditing.shared.backspace(source: textView.text, caret: Int32(NSMaxRange(range)))
        } else {
            return true
        }
        guard let edit else { return true }
        apply(edit, in: textView)
        return false
    }

    func format(_ command: MarkdownCommand) {
        guard let view, view.markedTextRange == nil else { return }
        view.becomeFirstResponder()
        let range = view.selectedRange
        let edit = MarkdownEditing.shared.format(source: view.text, start: Int32(range.location),
                                                 end: Int32(NSMaxRange(range)), command: command)
        apply(edit, in: view)
    }

    private func apply(_ edit: MarkdownEdit, in view: UITextView) {
        applying = true
        defer { applying = false }
        view.selectedRange = NSRange(location: Int(edit.start), length: Int(edit.length))
        if edit.replacement.isEmpty {
            if edit.length > 0 { view.deleteBackward() }
        } else {
            view.insertText(edit.replacement)
        }
        view.selectedRange = NSRange(location: Int(edit.caret), length: Int(edit.selectionLength))
        selection = view.selectedRange
        view.scrollRangeToVisible(selection)
        onChange?(view.text)
    }
}

struct MarkdownTextView: UIViewRepresentable {
    @Binding var text: String
    let editor: MarkdownEditor

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.font = .preferredFont(forTextStyle: .body)
        view.adjustsFontForContentSizeCategory = true
        view.textColor = .label
        view.backgroundColor = .clear
        view.smartQuotesType = .no
        view.smartDashesType = .no
        view.smartInsertDeleteType = .no
        view.alwaysBounceVertical = true
        view.keyboardDismissMode = .interactive
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        view.isEditable = context.environment.isEnabled
        bind(view)
    }

    func bind(_ view: UITextView) {
        editor.view = view
        editor.onChange = { [binding = $text] in binding.wrappedValue = $0 }
        editor.display(text, in: view)
        view.delegate = editor
    }
}
