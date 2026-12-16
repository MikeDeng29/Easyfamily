import Foundation

/// Links the app opens:
/// - `easyfamily://bind-device?code=123456`: the QR code an unbound iPad shows.
/// - `https://<invite host>/invite/<code>` (Universal Link from WeChat) and
///   `easyfamily://invite/<code>` / `easyfamily://invite?code=<code>`: a family invite.
enum FADeepLink: Equatable {
    case bindDevice(code: String)
    case invite(code: String)

    init?(url: URL) {
        let parts = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let query = { (name: String) in parts?.queryItems?.first(where: { $0.name == name })?.value }
        let path = url.pathComponents.filter { $0 != "/" }

        if url.scheme == "easyfamily" {
            switch url.host {
            case "bind-device":
                guard let c = query("code")?.filter(\.isNumber), c.count == 6 else { return nil }
                self = .bindDevice(code: c)
            case "invite":
                guard let c = query("code") ?? path.first, !c.isEmpty else { return nil }
                self = .invite(code: c)
            default:
                return nil
            }
            return
        }
        if url.scheme == "https", let i = path.firstIndex(of: "invite"), i + 1 < path.count {
            self = .invite(code: path[i + 1])
            return
        }
        return nil
    }
}

/// The last link opened, waiting for a screen that can handle it (after login if needed).
@MainActor
final class FADeepLinkCenter: ObservableObject {
    static let shared = FADeepLinkCenter()
    @Published var pending: FADeepLink?
    /// A link a guest chose to answer after logging in (not published, so the guest screen
    /// does not show it again).
    var afterLogin: FADeepLink?

    func open(_ url: URL) {
        if let link = FADeepLink(url: url) { pending = link }
    }
}
