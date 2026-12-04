import SwiftUI

struct RootView: View {
    @EnvironmentObject private var session: AuthSession
    @ObservedObject private var device = FADeviceStore.shared

    var body: some View {
        content
            // Custom scheme (iPad QR code, invite) and Universal Links from WeChat.
            .onOpenURL { FADeepLinkCenter.shared.open($0) }
    }

    @ViewBuilder
    private var content: some View {
        if let binding = device.binding {
            // Shared family iPad: no personal login, whole-week menu.
            IPadMenuView(binding: binding)
        } else if session.isLoggedIn {
            MainTabView(session: session)
        } else {
            // Not logged in: guests can read the shared city menu.
            GuestMenuView()
        }
    }
}
