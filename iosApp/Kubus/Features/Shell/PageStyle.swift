import SwiftUI

extension View {
    /// The one way to set up a page's title and background:
    /// `.large` for lists, `.inline` for a single note, the map and sheets.
    func page(_ title: LocalizedStringKey, _ mode: NavigationBarItem.TitleDisplayMode) -> some View {
        page(Text(title), mode)
    }

    func page(_ title: Text, _ mode: NavigationBarItem.TitleDisplayMode) -> some View {
        modifier(PageStyle(title: title, mode: mode))
    }
}

private struct PageStyle: ViewModifier {
    @Environment(\.colorScheme) private var colorScheme
    let title: Text
    let mode: NavigationBarItem.TitleDisplayMode

    func body(content: Content) -> some View {
        content
            .scrollContentBackground(.hidden)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(KubusColors.canvas(for: colorScheme))
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(mode)
            .toolbarTitleAlignment(.leading)
    }
}
