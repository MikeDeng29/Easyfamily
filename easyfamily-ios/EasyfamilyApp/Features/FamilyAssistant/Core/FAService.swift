import Foundation

/// Everything the family assistant screens need from the server; one method per endpoint
/// of the v1 contract. `familyId: nil` means "my default family".
///
/// A bound iPad has no personal login: it calls with its device token and passes
/// `actingMemberId` (the member picked in "我是谁") for likes and added dishes.
@MainActor
protocol FAService: AnyObject {
    // 1. Families
    func families() async throws -> [FAFamily]
    func familyDetail(_ familyId: String) async throws -> FAFamilyDetail
    func createFamily(name: String) async throws -> FAFamilyDetail
    func setDefaultFamily(_ familyId: String) async throws -> [FAFamily]
    func renameFamily(_ familyId: String, name: String) async throws -> FAFamilyDetail
    func transferHead(_ familyId: String, to memberId: String) async throws
    func leaveFamily(_ familyId: String) async throws
    func addOfflineMember(_ familyId: String, displayName: String, relation: Relation?, ageBand: AgeBand?, guardianConsent: Bool) async throws -> FAMember
    func removeMember(_ familyId: String, memberId: String) async throws

    // 2. Invites
    func createInvite(_ familyId: String, displayName: String, relation: Relation?) async throws -> FAInvite
    func resendInvite(_ familyId: String, memberId: String) async throws -> FAInvite
    func familyInvites(_ familyId: String) async throws -> [FAInvite]
    func revokeInvite(_ familyId: String, code: String) async throws
    func myInvites() async throws -> [FAInvite]
    /// Public preview of an invite link (no login needed).
    func invitePreview(code: String) async throws -> FAInvite
    func acceptInvite(code: String, setDefault: Bool) async throws -> FAFamilyDetail
    func declineInvite(code: String) async throws

    // 3. Diet (my own profile)
    func myDiet() async throws -> FADiet
    func updateMyDiet(avoid: [String], allergies: [String], consent: Bool) async throws -> FADiet

    // 4. Menu settings
    func preferences(_ familyId: String) async throws -> FAPreferences
    func updatePreferences(_ familyId: String, city: String, cuisines: [String]) async throws -> FAPreferences
    func cities() async throws -> [String]
    func schedule(_ familyId: String) async throws -> [FAScheduleMember]
    func updateSchedule(_ familyId: String, memberId: String, weekday: FAMealFlags, weekend: FAMealFlags) async throws
    func mealChanges(_ familyId: String, from: String, to: String) async throws -> [FAMealChange]
    func createMealChange(_ familyId: String, _ request: FAMealChangeRequest) async throws -> FAMealChangeResult
    func deleteMealChange(_ familyId: String, changeId: String) async throws

    // 5. Weekly menu
    func weekMenu(familyId: String?, weekOf: String) async throws -> FAWeekMenu
    func generateWeek(familyId: String?, weekOf: String) async throws -> FAWeekMenu
    func addItem(familyId: String?, date: String, meal: MealKind, dishName: String, actingMemberId: String?) async throws -> FAMenuItem
    func deleteItem(_ itemId: String) async throws -> FADeleteResult
    func restoreItem(_ itemId: String) async throws -> FAMenuItem
    func swapItem(_ itemId: String) async throws -> FAMenuItem
    func undoSwap(_ itemId: String) async throws -> FAMenuItem
    func adjustMeal(familyId: String?, date: String, meal: MealKind) async throws -> FAAdjustResult
    func undoAdjustment(_ adjustmentId: String) async throws
    func setLike(_ itemId: String, liked: Bool, actingMemberId: String?) async throws -> FAMenuItem
    func itemDetail(_ itemId: String) async throws -> FADishDetail

    // 6. Guest
    func guestMenu(city: String, weekOf: String) async throws -> FAWeekMenu

    // 7. Shared device
    func devices(_ familyId: String) async throws -> [FADevice]
    func bindDevice(_ familyId: String, pairingCode: String) async throws -> FADevice
    func unbindDevice(_ familyId: String, deviceId: String) async throws
    func startPairing(deviceName: String) async throws -> FAPairing
    func pollPairing(code: String, pollSecret: String) async throws -> FAPairingStatus
    func deviceMe() async throws -> FADeviceMe

    // 8. Family data on the shared device: the head sets a PIN, the iPad unlocks with it
    func setDevicePin(_ familyId: String, deviceId: String, pin: String) async throws
    func removeDevicePin(_ familyId: String, deviceId: String) async throws
    func unlockDevice(pin: String) async throws -> FADeviceUnlock
    func lockDevice() async throws
    func deviceFinance(month: String, unlockToken: String) async throws -> FADeviceFinance
    func deviceBills(month: String, unlockToken: String) async throws -> [BillItemDto]
    func deviceVehicles(unlockToken: String) async throws -> [VehicleItemDto]
    func deviceVehicleRecords(_ vehicleId: Int64, unlockToken: String) async throws -> [MaintenanceRecordDto]
}

/// Errors with the contract's public codes, so screens can react to specific cases.
struct FAError: LocalizedError, Equatable {
    let code: String
    let message: String

    var errorDescription: String? { message }

    static let offline = FAError(code: "OFFLINE", message: "网络不可用，联网后再试")
    static func code(_ code: String, _ message: String) -> FAError { FAError(code: code, message: message) }
}

extension Error {
    /// Connection problems: show the cached menu read-only.
    var faIsOffline: Bool {
        if let fa = self as? FAError { return fa.code == "OFFLINE" }
        if let url = self as? URLError {
            return [.notConnectedToInternet, .networkConnectionLost, .timedOut, .cannotConnectToHost,
                    .cannotFindHost, .dataNotAllowed, .internationalRoamingOff].contains(url.code)
        }
        return false
    }

    var faCode: String? {
        if let fa = self as? FAError { return fa.code }
        if let api = self as? ApiError { return api.code }
        return nil
    }

    /// User-facing text.
    var faMessage: String {
        if faIsOffline { return FAError.offline.message }
        if let fa = self as? FAError { return fa.message }
        if let api = self as? ApiError { return FAErrorText.text(for: api.code) ?? api.message }
        return localizedDescription
    }
}

enum FAErrorText {
    static func text(for code: String?) -> String? {
        switch code {
        case "FAMILY_FORBIDDEN": return "只有户主可以这样做"
        case "FAMILY_NOT_FOUND": return "找不到这个家庭，可能已经退出了"
        case "INVITE_INVALID": return "邀请已过期或已经用过了"
        case "FAMILY_ALREADY_MEMBER": return "你已经在这个家里了"
        case "DIET_CONSENT_REQUIRED": return "保存忌口和过敏前，需要先同意"
        case "MEAL_PAST": return "这餐已经过去了，不能再改"
        case "MENU_SWAP_NOT_ALLOWED": return "家人加的菜只能移出，不能换一道"
        case "RATE_LIMITED": return "操作太频繁了，稍后再试"
        case "MENU_GENERATING": return "正在排菜单，稍后刷新"
        case "MENU_GENERATE_FAILED": return "菜单没排好，可以重试"
        case "MENU_CITY_NOT_SUPPORTED": return "这个城市暂时还没有推荐"
        case "MENU_UNDO_EXPIRED": return "已经超过 10 分钟，不能撤销了"
        case "DEVICE_ACTION_NOT_ALLOWED": return "删菜和改设置请用手机"
        case "DEVICE_MEMBER_REQUIRED": return "先选一下“我是谁”"
        case "DEVICE_PAIRING_INVALID": return "绑定码不对或已过期"
        case "DEVICE_DATA_DISABLED": return "户主还没有为这台 iPad 打开家庭数据"
        case "DEVICE_DATA_LOCKED": return "请输入设备密码"
        case "DEVICE_PIN_WRONG": return "密码不对，再试一次"
        case "DEVICE_PIN_LOCKED": return "输错次数太多，15 分钟后再试"
        default: return nil
        }
    }
}

/// Picks the service implementation.
///
/// The real backend is the default. Simulator launch arguments (Edit Scheme → Arguments):
///   -faMock YES           use sample data, no server needed
///   -faSimulate offline   menu calls fail as offline (shows the cached menu)
///   -faSimulate fail      "现在生成" fails
@MainActor
enum FAServices {
    static var useMock: Bool { UserDefaults.standard.bool(forKey: "faMock") }
    static var simulate: String? { UserDefaults.standard.string(forKey: "faSimulate") }

    /// Signed-in phone user.
    @MainActor
    static func forUser(_ session: AuthSession) -> FAService {
        if useMock { return FAMockService.shared }
        return FALiveService(tokenProvider: { @MainActor [weak session] in session?.accessToken },
                             refresh: { [weak session] in await session?.refreshAccessToken() })
    }

    /// Guest, no credentials.
    static func forGuest() -> FAService {
        if useMock { return FAMockService.shared }
        return FALiveService(tokenProvider: { nil }, refresh: { nil })
    }

    /// Bound iPad, device token.
    static func forDevice(token: String) -> FAService {
        if useMock { return FAMockService.shared }
        return FALiveService(tokenProvider: { token }, refresh: { nil })
    }
}
