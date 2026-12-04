import Foundation
import SwiftUI

/// App-wide state for the family assistant on the phone: my families, the default one,
/// and the menu weeks loaded so far (shared by the home card and the menu page).
@MainActor
final class FamilyContext: ObservableObject {
    @Published private(set) var families: [FAFamily] = []
    @Published private(set) var loadError: String?
    @Published private(set) var loading = false
    /// Bumped whenever something changes the menu, so open screens reload.
    @Published private(set) var menuRevision = 0
    /// Invitations to my phone number found at startup. Families are not loaded until they are
    /// answered, because the server creates "<昵称>的家" on the first family call
    /// (登录后先看邀请，不会重复建家).
    @Published private(set) var pendingInvites: [FAInvite] = []
    private var inviteGate: Bool?

    let service: FAService

    init(service: FAService) {
        self.service = service
    }

    var current: FAFamily? { families.first(where: \.isDefault) ?? families.first }

    func load() async {
        if inviteGate == nil {
            let postponed = Set(UserDefaults.standard.stringArray(forKey: "fa.postponedInvites") ?? [])
            let invites = ((try? await service.myInvites()) ?? []).filter { !postponed.contains($0.code) }
            if inviteGate == nil {
                // Keep an invite opened from a link (offerInvite) ahead of the ones found here.
                pendingInvites += invites.filter { inv in !pendingInvites.contains { $0.code == inv.code } }
                inviteGate = !pendingInvites.isEmpty
            }
        }
        if inviteGate == true { return }
        loading = true
        defer { loading = false }
        do {
            families = try await service.families()
            loadError = nil
        } catch {
            loadError = error.faMessage
        }
    }

    /// Called once the invitation prompt is answered (accepted, declined or postponed).
    func finishInvites(postponed: [String] = []) async {
        if !postponed.isEmpty {
            let old = UserDefaults.standard.stringArray(forKey: "fa.postponedInvites") ?? []
            UserDefaults.standard.set(old + postponed, forKey: "fa.postponedInvites")
        }
        inviteGate = false
        pendingInvites = []
        await load()
        menuChanged()
    }

    /// An invite link was opened (WeChat or `easyfamily://invite/`): show it in the invitation
    /// prompt, even if it was postponed before.
    func offerInvite(code: String) async throws {
        let inv = try await service.invitePreview(code: code)
        guard inv.status == "PENDING" else { throw FAError.code("INVITE_INVALID", FAErrorText.text(for: "INVITE_INVALID")!) }
        if let fid = inv.familyId, families.contains(where: { $0.familyId == fid }) {
            throw FAError.code("FAMILY_ALREADY_MEMBER", FAErrorText.text(for: "FAMILY_ALREADY_MEMBER")!)
        }
        pendingInvites.removeAll { $0.code == inv.code }
        pendingInvites.insert(inv, at: 0)
    }

    func ensureLoaded() async {
        if families.isEmpty { await load() }
    }

    func setDefault(_ familyId: String) async throws {
        families = try await service.setDefaultFamily(familyId)
        menuChanged()
    }

    func menuChanged() { menuRevision += 1 }
}

/// Last menu seen per family + week, kept on disk so the menu still shows offline.
enum FAMenuCache {
    struct Entry: Codable {
        let menu: FAWeekMenu
        let savedAt: Date
    }

    private static var dir: URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        let url = base.appendingPathComponent("fa-menu", isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    private static func file(_ scope: String, _ weekOf: String) -> URL {
        let safe = scope.replacingOccurrences(of: "/", with: "_")
        return dir.appendingPathComponent("\(safe)-\(weekOf).json")
    }

    static func save(_ menu: FAWeekMenu, scope: String) {
        guard let data = try? JSONEncoder().encode(Entry(menu: menu, savedAt: Date())) else { return }
        try? data.write(to: file(scope, menu.weekOf), options: .atomic)
    }

    static func load(scope: String, weekOf: String) -> Entry? {
        guard let data = try? Data(contentsOf: file(scope, weekOf)) else { return nil }
        return try? JSONDecoder().decode(Entry.self, from: data)
    }

    static func clear() {
        try? FileManager.default.removeItem(at: dir)
    }
}

/// What a guest tapped before logging in, finished right after login ("登录后接着点喜欢").
struct FAGuestIntent: Codable, Equatable {
    enum Action: String, Codable { case like, add }
    let action: Action
    let date: String
    let meal: MealKind
    let dishName: String

    private static let key = "fa.guestIntent"

    static func save(_ intent: FAGuestIntent?) {
        if let intent, let data = try? JSONEncoder().encode(intent) {
            UserDefaults.standard.set(data, forKey: key)
        } else {
            UserDefaults.standard.removeObject(forKey: key)
        }
    }

    static func take() -> FAGuestIntent? {
        defer { save(nil) }
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(FAGuestIntent.self, from: data)
    }
}
