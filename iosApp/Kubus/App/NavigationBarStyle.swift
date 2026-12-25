import UIKit

/// Inline titles as in Mail. By default a subtitle shrinks the title and sits right under it.
@MainActor
enum NavigationBarStyle {
    static func apply() {
        let subtitleFont = UIFont.preferredFont(forTextStyle: .caption1)
        let spacing = NSMutableParagraphStyle()
        // Extra line height goes above the text; a baseline offset would cut off descenders.
        spacing.minimumLineHeight = subtitleFont.lineHeight + 3
        spacing.lineBreakMode = .byTruncatingTail

        let appearance = UINavigationBarAppearance()
        appearance.configureWithTransparentBackground()
        appearance.titleTextAttributes = [.font: UIFont.preferredFont(forTextStyle: .headline)]
        appearance.subtitleTextAttributes = [
            .font: subtitleFont,
            .foregroundColor: UIColor.secondaryLabel,
            .paragraphStyle: spacing
        ]

        let bar = UINavigationBar.appearance()
        bar.standardAppearance = appearance
        bar.compactAppearance = appearance
        bar.scrollEdgeAppearance = appearance
    }
}
