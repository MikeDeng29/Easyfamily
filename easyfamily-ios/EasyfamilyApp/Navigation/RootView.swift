import SwiftUI

struct RootView: View {
    @EnvironmentObject private var session: AuthSession
    @ObservedObject private var device = FADeviceStore.shared
    @ObservedObject private var links = FADeepLinkCenter.shared
    /// This iPad is someone's own, not the family's: show the same app as on a phone.
    @AppStorage(FADeviceStore.personalKey) private var personalIPad = false

    var body: some View {
        content
            // Custom scheme (iPad QR code, invite) and Universal Links from WeChat.
            .onOpenURL { FADeepLinkCenter.shared.open($0) }
            // Invites and binding codes are handled by the personal app.
            .onChange(of: links.pending) { _, link in
                if link != nil, device.binding == nil { personalIPad = true }
            }
    }

    @ViewBuilder
    private var content: some View {
        if let binding = device.binding {
            // Shared family iPad: no personal login, whole-week menu.
            IPadMenuView(binding: binding)
        } else if UIDevice.current.userInterfaceIdiom == .pad && !personalIPad {
            // First run on an iPad: connect it to the family once, then it always opens on the menu.
            DeviceBindView(session: session) { personalIPad = true }
        } else if session.isLoggedIn {
            MainTabView(session: session)
        } else {
            // Not logged in: guests can read the shared city menu.
            GuestMenuView()
        }
    }
}
