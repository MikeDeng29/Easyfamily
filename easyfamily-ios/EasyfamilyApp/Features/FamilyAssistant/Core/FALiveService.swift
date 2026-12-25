import Foundation

/// Real backend for the family assistant (contract v1, feature/family-assistant-backend).
/// Same `{ code, message, data }` envelope as `APIClient`, plus the `X-Acting-Member` header
/// a bound iPad sends for likes and added dishes.
@MainActor
final class FALiveService: FAService {
    private let tokenProvider: () async -> String?
    private let refresh: () async -> String?
    private let session: URLSession
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    init(tokenProvider: @escaping () async -> String?, refresh: @escaping () async -> String?, session: URLSession = .shared) {
        self.tokenProvider = tokenProvider
        self.refresh = refresh
        self.session = session
    }

    // MARK: - Transport

    private func call<T: Decodable>(_ method: String, _ path: String, query: [String: String?] = [:],
                                    body: (any Encodable)? = nil, actingMemberId: String? = nil,
                                    unlockToken: String? = nil) async throws -> T {
        var components = URLComponents(string: Config.apiBaseURL + path)
        let items = query.compactMap { k, v in v.map { URLQueryItem(name: k, value: $0) } }
        if !items.isEmpty { components?.queryItems = items }
        guard let url = components?.url else { throw FAError.code("INVALID_PARAM", "地址不对：\(path)") }

        func makeRequest(token: String?) throws -> URLRequest {
            var r = URLRequest(url: url)
            r.httpMethod = method
            r.timeoutInterval = 20
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            if let token { r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
            if let actingMemberId { r.setValue(actingMemberId, forHTTPHeaderField: "X-Acting-Member") }
            if let unlockToken { r.setValue(unlockToken, forHTTPHeaderField: "X-Device-Unlock") }
            if let body { r.httpBody = try encoder.encode(body) }
            return r
        }

        let token = await tokenProvider()
        var (data, response) = try await session.data(for: makeRequest(token: token))
        if (response as? HTTPURLResponse)?.statusCode == 401, let newToken = await refresh() {
            (data, response) = try await session.data(for: makeRequest(token: newToken))
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            throw status == 401 ? FAError.code("UNAUTHORIZED", "登录已过期，请重新登录") : FAError.code("HTTP_\(status)", "服务器出错了（\(status)）")
        }
        let envelope = try decoder.decode(ApiResponse<T>.self, from: data)
        guard envelope.code == "OK" else {
            throw FAError.code(envelope.code, FAErrorText.text(for: envelope.code) ?? envelope.message ?? envelope.code)
        }
        if let value = envelope.data { return value }
        if let empty = OptionalData() as? T { return empty }
        throw FAError.code("EMPTY", "服务器没有返回数据")
    }

    private func send(_ method: String, _ path: String, body: (any Encodable)? = nil) async throws {
        let _: OptionalData = try await call(method, path, body: body)
    }

    /// Accepts any (or no) `data` for endpoints we don't read.
    private struct OptionalData: Decodable {
        init(from decoder: Decoder) throws {}
        init() {}
    }

    private func esc(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? s }

    // MARK: - 1. Families

    func families() async throws -> [FAFamily] { try await call("GET", "/api/v1/families") }

    func familyDetail(_ familyId: String) async throws -> FAFamilyDetail {
        try await call("GET", "/api/v1/families/\(esc(familyId))")
    }

    func createFamily(name: String) async throws -> FAFamilyDetail {
        try await call("POST", "/api/v1/families", body: ["name": name])
    }

    func setDefaultFamily(_ familyId: String) async throws -> [FAFamily] {
        try await call("PUT", "/api/v1/families/default", body: ["familyId": familyId])
    }

    func renameFamily(_ familyId: String, name: String) async throws -> FAFamilyDetail {
        try await call("PATCH", "/api/v1/families/\(esc(familyId))", body: ["name": name])
    }

    func transferHead(_ familyId: String, to memberId: String) async throws {
        try await send("POST", "/api/v1/families/\(esc(familyId))/transfer-head", body: ["memberId": memberId])
    }

    func leaveFamily(_ familyId: String) async throws {
        try await send("POST", "/api/v1/families/\(esc(familyId))/leave")
    }

    private struct AddMemberBody: Encodable {
        let displayName: String
        let relation: Relation?
        let ageBand: AgeBand?
        let guardianConsent: Bool?
    }

    func addOfflineMember(_ familyId: String, displayName: String, relation: Relation?, ageBand: AgeBand?, guardianConsent: Bool) async throws -> FAMember {
        try await call("POST", "/api/v1/families/\(esc(familyId))/members",
                       body: AddMemberBody(displayName: displayName, relation: relation, ageBand: ageBand,
                                           guardianConsent: ageBand?.isMinor == true ? guardianConsent : nil))
    }

    func removeMember(_ familyId: String, memberId: String) async throws {
        try await send("DELETE", "/api/v1/families/\(esc(familyId))/members/\(esc(memberId))")
    }

    // MARK: - 2. Invites

    private struct InviteBody: Encodable {
        var displayName: String?
        var relation: Relation?
        var memberId: String?
    }

    func createInvite(_ familyId: String, displayName: String, relation: Relation?) async throws -> FAInvite {
        try await call("POST", "/api/v1/families/\(esc(familyId))/invites", body: InviteBody(displayName: displayName, relation: relation))
    }

    func resendInvite(_ familyId: String, memberId: String) async throws -> FAInvite {
        try await call("POST", "/api/v1/families/\(esc(familyId))/invites", body: InviteBody(memberId: memberId))
    }

    func familyInvites(_ familyId: String) async throws -> [FAInvite] {
        try await call("GET", "/api/v1/families/\(esc(familyId))/invites")
    }

    func revokeInvite(_ familyId: String, code: String) async throws {
        try await send("DELETE", "/api/v1/families/\(esc(familyId))/invites/\(esc(code))")
    }

    func myInvites() async throws -> [FAInvite] { try await call("GET", "/api/v1/invites/mine") }

    func invitePreview(code: String) async throws -> FAInvite {
        try await call("GET", "/api/v1/public/invites/\(esc(code))")
    }

    func acceptInvite(code: String, setDefault: Bool) async throws -> FAFamilyDetail {
        try await call("POST", "/api/v1/invites/\(esc(code))/accept", body: ["setDefault": setDefault])
    }

    func declineInvite(code: String) async throws {
        try await send("POST", "/api/v1/invites/\(esc(code))/decline")
    }

    // MARK: - 3. Diet

    private struct DietBody: Encodable { let avoid: [String]; let allergies: [String]; let consent: Bool }

    func myDiet() async throws -> FADiet { try await call("GET", "/api/v1/me/diet") }

    func updateMyDiet(avoid: [String], allergies: [String], consent: Bool) async throws -> FADiet {
        try await call("PUT", "/api/v1/me/diet", body: DietBody(avoid: avoid, allergies: allergies, consent: consent))
    }

    // MARK: - 4. Menu settings

    private struct PrefsBody: Encodable { let city: String; let cuisines: [String] }

    func preferences(_ familyId: String) async throws -> FAPreferences {
        try await call("GET", "/api/v1/families/\(esc(familyId))/menu-preferences")
    }

    func updatePreferences(_ familyId: String, city: String, cuisines: [String]) async throws -> FAPreferences {
        try await call("PUT", "/api/v1/families/\(esc(familyId))/menu-preferences", body: PrefsBody(city: city, cuisines: cuisines))
    }

    func cities() async throws -> [String] { try await call("GET", "/api/v1/public/menu/cities") }

    func schedule(_ familyId: String) async throws -> [FAScheduleMember] {
        let r: FAScheduleResponse = try await call("GET", "/api/v1/families/\(esc(familyId))/meal-schedule")
        return r.members
    }

    private struct ScheduleBody: Encodable { let weekday: FAMealFlags; let weekend: FAMealFlags }

    func updateSchedule(_ familyId: String, memberId: String, weekday: FAMealFlags, weekend: FAMealFlags) async throws {
        try await send("PUT", "/api/v1/families/\(esc(familyId))/meal-schedule/\(esc(memberId))",
                       body: ScheduleBody(weekday: weekday, weekend: weekend))
    }

    func mealChanges(_ familyId: String, from: String, to: String) async throws -> [FAMealChange] {
        try await call("GET", "/api/v1/families/\(esc(familyId))/meal-changes", query: ["from": from, "to": to])
    }

    func createMealChange(_ familyId: String, _ request: FAMealChangeRequest) async throws -> FAMealChangeResult {
        try await call("POST", "/api/v1/families/\(esc(familyId))/meal-changes", body: request)
    }

    func deleteMealChange(_ familyId: String, changeId: String) async throws {
        try await send("DELETE", "/api/v1/families/\(esc(familyId))/meal-changes/\(esc(changeId))")
    }

    // MARK: - 5. Weekly menu

    func weekMenu(familyId: String?, weekOf: String) async throws -> FAWeekMenu {
        try await call("GET", "/api/v1/menu/weekly", query: ["weekOf": weekOf, "familyId": familyId])
    }

    private struct GenerateBody: Encodable { let weekOf: String; let familyId: String? }

    func generateWeek(familyId: String?, weekOf: String) async throws -> FAWeekMenu {
        try await call("POST", "/api/v1/menu/weekly/generate", body: GenerateBody(weekOf: weekOf, familyId: familyId))
    }

    private struct AddItemBody: Encodable { let date: String; let mealType: MealKind; let dishName: String; let familyId: String? }

    func addItem(familyId: String?, date: String, meal: MealKind, dishName: String, actingMemberId: String?) async throws -> FAMenuItem {
        try await call("POST", "/api/v1/menu/items", body: AddItemBody(date: date, mealType: meal, dishName: dishName, familyId: familyId),
                       actingMemberId: actingMemberId)
    }

    func deleteItem(_ itemId: String) async throws -> FADeleteResult {
        do {
            return try await call("DELETE", "/api/v1/menu/items/\(esc(itemId))")
        } catch let e as FAError where e.code == "EMPTY" {
            return FADeleteResult(undoToken: nil, undoExpiresAt: nil) // backend without undo yet
        }
    }

    func restoreItem(_ itemId: String) async throws -> FAMenuItem {
        try await call("POST", "/api/v1/menu/items/\(esc(itemId))/restore")
    }

    func swapItem(_ itemId: String) async throws -> FAMenuItem {
        try await call("POST", "/api/v1/menu/items/\(esc(itemId))/swap")
    }

    func undoSwap(_ itemId: String) async throws -> FAMenuItem {
        try await call("POST", "/api/v1/menu/items/\(esc(itemId))/swap/undo")
    }

    private struct AdjustBody: Encodable { let date: String; let mealType: MealKind; let familyId: String? }

    func adjustMeal(familyId: String?, date: String, meal: MealKind) async throws -> FAAdjustResult {
        try await call("POST", "/api/v1/menu/meals/adjust", body: AdjustBody(date: date, mealType: meal, familyId: familyId))
    }

    func undoAdjustment(_ adjustmentId: String) async throws {
        try await send("DELETE", "/api/v1/menu/adjustments/\(esc(adjustmentId))")
    }

    func setLike(_ itemId: String, liked: Bool, actingMemberId: String?) async throws -> FAMenuItem {
        try await call(liked ? "PUT" : "DELETE", "/api/v1/menu/items/\(esc(itemId))/like", actingMemberId: actingMemberId)
    }

    func itemDetail(_ itemId: String) async throws -> FADishDetail {
        try await call("GET", "/api/v1/menu/items/\(esc(itemId))/detail")
    }

    // MARK: - 6. Guest

    func guestMenu(city: String, weekOf: String) async throws -> FAWeekMenu {
        try await call("GET", "/api/v1/public/menu/weekly", query: ["city": city, "weekOf": weekOf])
    }

    // MARK: - 7. Devices

    func devices(_ familyId: String) async throws -> [FADevice] {
        try await call("GET", "/api/v1/families/\(esc(familyId))/devices")
    }

    func bindDevice(_ familyId: String, pairingCode: String) async throws -> FADevice {
        try await call("POST", "/api/v1/families/\(esc(familyId))/devices", body: ["pairingCode": pairingCode])
    }

    func unbindDevice(_ familyId: String, deviceId: String) async throws {
        try await send("DELETE", "/api/v1/families/\(esc(familyId))/devices/\(esc(deviceId))")
    }

    func startPairing(deviceName: String) async throws -> FAPairing {
        try await call("POST", "/api/v1/public/devices/pairing", body: ["deviceName": deviceName])
    }

    func pollPairing(code: String, pollSecret: String) async throws -> FAPairingStatus {
        try await call("GET", "/api/v1/public/devices/pairing/\(esc(code))", query: ["pollSecret": pollSecret])
    }

    func deviceMe() async throws -> FADeviceMe { try await call("GET", "/api/v1/device/me") }

    // MARK: - 8. Family data on the shared device

    func setDevicePin(_ familyId: String, deviceId: String, pin: String) async throws {
        try await send("PUT", "/api/v1/families/\(esc(familyId))/devices/\(esc(deviceId))/pin", body: ["pin": pin])
    }

    func removeDevicePin(_ familyId: String, deviceId: String) async throws {
        try await send("DELETE", "/api/v1/families/\(esc(familyId))/devices/\(esc(deviceId))/pin")
    }

    func unlockDevice(pin: String) async throws -> FADeviceUnlock {
        try await call("POST", "/api/v1/device/unlock", body: ["pin": pin])
    }

    func lockDevice() async throws { try await send("POST", "/api/v1/device/lock") }

    func deviceFinance(month: String, unlockToken: String) async throws -> FADeviceFinance {
        try await call("GET", "/api/v1/device/finance", query: ["month": month], unlockToken: unlockToken)
    }

    func deviceBills(month: String, unlockToken: String) async throws -> [BillItemDto] {
        try await call("GET", "/api/v1/device/bills", query: ["month": month], unlockToken: unlockToken)
    }

    func deviceVehicles(unlockToken: String) async throws -> [VehicleItemDto] {
        try await call("GET", "/api/v1/device/vehicles", unlockToken: unlockToken)
    }

    func deviceVehicleRecords(_ vehicleId: Int64, unlockToken: String) async throws -> [MaintenanceRecordDto] {
        try await call("GET", "/api/v1/device/vehicles/\(vehicleId)/records", unlockToken: unlockToken)
    }
}
