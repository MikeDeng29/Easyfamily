import Foundation

// Models for the family assistant (家庭助手). Field names mirror the backend contract
// (api/family-assistant-contract.md, v1 draft of 2026-12-04) so the live service decodes
// them directly. Dates are yyyy-MM-dd and times ISO-8601 local China time, kept as strings.

// MARK: - Shared enums

enum MealKind: String, Codable, CaseIterable, Identifiable, Hashable {
    case breakfast = "BREAKFAST"
    case lunch = "LUNCH"
    case dinner = "DINNER"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .breakfast: return "早餐"
        case .lunch: return "午餐"
        case .dinner: return "晚餐"
        }
    }

    var index: Int { MealKind.allCases.firstIndex(of: self) ?? 0 }
}

enum FamilyRole: String, Codable, Hashable {
    case head = "HEAD"
    case member = "MEMBER"
}

enum Relation: String, Codable, CaseIterable, Identifiable, Hashable {
    case spouse = "SPOUSE", child = "CHILD", parent = "PARENT", sibling = "SIBLING", grandparent = "GRANDPARENT", other = "OTHER"
    var id: String { rawValue }
}

enum AgeBand: String, Codable, CaseIterable, Identifiable, Hashable {
    case child = "CHILD"
    case teen = "TEEN"
    case adult = "ADULT"
    case senior = "SENIOR"

    var id: String { rawValue }

    var label: String {
        switch self {
        case .child: return "14 岁以下"
        case .teen: return "14–17 岁"
        case .adult: return "成人"
        case .senior: return "老人"
        }
    }

    var isMinor: Bool { self == .child || self == .teen }
}

enum MemberStatus: String, Codable, Hashable {
    case active = "ACTIVE"
    case pending = "PENDING"
}

/// One character for an avatar circle: "奶奶" → "奶", "小朋友" → "宝".
func faAvatarText(_ name: String) -> String {
    if name.contains("小朋友") || name.contains("宝宝") { return "宝" }
    return String(name.prefix(1)).uppercased()
}

// MARK: - Family

struct FAFamily: Identifiable, Codable, Hashable {
    let familyId: String
    var name: String
    var myRole: FamilyRole
    var myMemberId: String
    var isDefault: Bool
    var headName: String
    var memberCount: Int
    var pendingCount: Int

    var id: String { familyId }
    var iAmHead: Bool { myRole == .head }
}

struct FAFamilyDetail: Codable, Hashable {
    let familyId: String
    var name: String
    var myRole: FamilyRole
    var myMemberId: String
    var isDefault: Bool
    var members: [FAMember]

    var iAmHead: Bool { myRole == .head }
}

struct FAMember: Identifiable, Codable, Hashable {
    let memberId: String
    var displayName: String
    var relation: Relation?
    var ageBand: AgeBand?
    var role: FamilyRole
    var status: MemberStatus
    var hasApp: Bool
    var isMe: Bool
    var phoneMasked: String?

    var id: String { memberId }
    var isHead: Bool { role == .head }
    var avatar: String { faAvatarText(displayName) }
}

struct FAInvite: Identifiable, Codable, Hashable {
    let code: String
    var inviteUrl: String?
    var familyId: String?
    var familyName: String
    var memberId: String?
    var displayName: String
    var inviterName: String
    var phoneMasked: String?
    var status: String
    var expiresAt: String

    var id: String { code }
}

// MARK: - Diet, preferences

struct FADiet: Codable, Hashable {
    var avoid: [String]
    var allergies: [String]
    var consented: Bool?
}

struct FAPreferences: Codable, Hashable {
    var city: String
    var cuisines: [String]
    /// Head's recent city differs from the menu city: ask, never switch automatically.
    var suggestedCity: String?
    var canEdit: Bool

    static let allCuisines = ["本帮菜", "江浙菜", "粤菜", "川湘菜", "北方面食", "清淡家常"]
}

// MARK: - Who eats at home

struct FAMealFlags: Codable, Hashable {
    var breakfast: Bool
    var lunch: Bool
    var dinner: Bool

    static let all = FAMealFlags(breakfast: true, lunch: true, dinner: true)

    subscript(meal: MealKind) -> Bool {
        get {
            switch meal {
            case .breakfast: return breakfast
            case .lunch: return lunch
            case .dinner: return dinner
            }
        }
        set {
            switch meal {
            case .breakfast: breakfast = newValue
            case .lunch: lunch = newValue
            case .dinner: dinner = newValue
            }
        }
    }
}

enum DayType: String, CaseIterable, Identifiable, Hashable {
    case weekday, weekend
    var id: String { rawValue }
    var label: String { self == .weekday ? "工作日" : "周末" }
}

struct FAScheduleMember: Identifiable, Codable, Hashable {
    let memberId: String
    var displayName: String
    var canEdit: Bool
    var weekday: FAMealFlags
    var weekend: FAMealFlags

    var id: String { memberId }
    var avatar: String { faAvatarText(displayName) }

    func flags(_ type: DayType) -> FAMealFlags { type == .weekday ? weekday : weekend }
}

struct FAScheduleResponse: Codable { let members: [FAScheduleMember] }

enum MealChangeType: String, Codable, CaseIterable, Identifiable, Hashable {
    case guests = "GUESTS"
    case away = "AWAY"
    case home = "HOME"

    var id: String { rawValue }
    var label: String {
        switch self {
        case .guests: return "有客人"
        case .away: return "有人不在家"
        case .home: return "有人额外在家"
        }
    }
}

struct FAMealChange: Identifiable, Codable, Hashable {
    let changeId: String
    var type: MealChangeType
    var memberId: String?
    var memberName: String?
    var guestCount: Int?
    var startDate: String
    var endDate: String
    var meals: [MealKind]
    var note: String?
    var createdByMemberId: String?
    /// Requested from the backend; may be missing in early builds.
    var createdByName: String?
    var canDelete: Bool

    var id: String { changeId }

    var title: String {
        switch type {
        case .guests: return "有客人 +\(guestCount ?? 0)"
        case .away: return "\(memberName ?? "家人") 不在家"
        case .home: return "\(memberName ?? "家人") 额外在家"
        }
    }

    var delta: Int {
        switch type {
        case .guests: return guestCount ?? 0
        case .away: return -1
        case .home: return 1
        }
    }

    func covers(date: String, meal: MealKind) -> Bool {
        startDate <= date && date <= endDate && meals.contains(meal)
    }
}

struct FAMealChangeRequest: Codable, Hashable {
    var type: MealChangeType
    var memberId: String?
    var guestCount: Int?
    var startDate: String
    var endDate: String
    var meals: [MealKind]
    var note: String?
}

struct FAAffectedMeal: Codable, Hashable {
    let date: String
    let mealType: MealKind
    let headcount: Int
    let targetDishCount: Int
    let currentDishCount: Int
}

struct FAMealChangeResult: Codable {
    let change: FAMealChange
    let affectedMeals: [FAAffectedMeal]
}

// MARK: - Weekly menu

enum MenuStatus: String, Codable, Hashable {
    case generated = "GENERATED"
    case notGenerated = "NOT_GENERATED"
    case failed = "FAILED"
}

enum DishSource: String, Codable, Hashable {
    case auto = "AUTO"
    case manual = "MANUAL"
}

struct FAMemberRef: Codable, Hashable {
    let memberId: String
    let displayName: String
}

struct FAMenuItem: Identifiable, Codable, Hashable {
    let itemId: String
    var date: String
    var mealType: MealKind
    var dishName: String
    var category: String?
    var cookMinutes: Int?
    /// Recommendation reason, shown as a tag ("本地时令").
    var reason: String?
    var source: DishSource
    var addedBy: FAMemberRef?
    var likeCount: Int
    var likedByMe: Bool
    var likedBy: [FAMemberRef]?
    var canSwap: Bool
    var canDelete: Bool
    var previousDishName: String?

    var id: String { itemId }
    var isManual: Bool { source == .manual }

    /// Tag text for the row: "家人添加 · 妈妈" or the short reason.
    var tagText: String? {
        if isManual { return "家人添加" + (addedBy.map { " · \($0.displayName)" } ?? "") }
        guard let r = reason, !r.isEmpty else { return nil }
        return r.count > 6 ? String(r.prefix(6)) : r
    }
}

struct FAMealAdjustment: Codable, Hashable {
    let adjustmentId: String
    let headcount: Int
    let addedItemIds: [String]
}

struct FAMenuMeal: Identifiable, Codable, Hashable {
    var mealType: MealKind
    var headcount: Int
    var targetDishCount: Int
    var isPast: Bool
    var items: [FAMenuItem]
    /// Requested from the backend (headcount top-up that can be undone).
    var adjustment: FAMealAdjustment?

    var id: String { mealType.rawValue }

    var countLabel: String {
        if headcount == 0 && items.isEmpty { return "不在家吃" }
        if mealType == .breakfast { return "固定 2 样" }
        return "\(items.count) 道"
    }

    /// More people than dishes: offer 按人数补菜.
    var needsTopUp: Bool { !isPast && mealType != .breakfast && headcount > 0 && items.count < targetDishCount }
}

struct FAMenuDay: Identifiable, Codable, Hashable {
    let date: String
    var dayLabel: String?
    var keyVegetables: [String]?
    var meals: [FAMenuMeal]

    var id: String { date }
    func meal(_ kind: MealKind) -> FAMenuMeal? { meals.first { $0.mealType == kind } }
}

struct FAWeekMenu: Codable, Hashable {
    var familyId: String?
    var familyName: String?
    var weekOf: String
    var city: String
    var cuisines: [String]?
    var status: MenuStatus
    var scheduledGenerateAt: String?
    var canGenerateNow: Bool?
    var seasonTip: String?
    var days: [FAMenuDay]

    func day(_ date: String) -> FAMenuDay? { days.first { $0.date == date } }

    /// Dishes family members added while the week is not generated yet.
    var manualItems: [FAMenuItem] { days.flatMap { $0.meals.flatMap(\.items) }.filter(\.isManual) }

    func item(_ id: String) -> FAMenuItem? {
        for d in days { for m in d.meals { if let i = m.items.first(where: { $0.itemId == id }) { return i } } }
        return nil
    }
}

struct FAAdjustResult: Codable {
    let adjustmentId: String?
    let headcount: Int
    let addedItems: [FAMenuItem]
}

struct FADeleteResult: Codable {
    /// Restore within 10 minutes via POST /menu/items/{id}/restore; nil = can't undo.
    let undoToken: String?
    let undoExpiresAt: String?
}

struct FADishDetail: Codable, Hashable {
    struct Ingredient: Codable, Hashable { let name: String; let quantity: String }
    var item: FAMenuItem
    var servings: Int
    var ingredients: [Ingredient]
    var steps: [String]
}

// MARK: - Shared device (iPad)

struct FADevice: Identifiable, Codable, Hashable {
    let deviceId: String
    var deviceName: String
    var boundAt: String?
    var boundByName: String?
    var lastSeenAt: String?
    /// The head has set a PIN, so this iPad can show bills, assets and vehicles.
    var dataEnabled: Bool?
    var id: String { deviceId }
}

struct FAPairing: Codable, Hashable {
    let pairingCode: String
    let pollSecret: String
    let qrPayload: String
    let expiresAt: String
}

struct FAPairingStatus: Codable, Hashable {
    enum Status: String, Codable { case waiting = "WAITING", bound = "BOUND", expired = "EXPIRED" }
    let status: Status
    let deviceToken: String?
    let familyId: String?
    let familyName: String?
}

struct FADeviceMember: Identifiable, Codable, Hashable {
    let memberId: String
    let displayName: String
    let ageBand: AgeBand?
    var id: String { memberId }
    var avatar: String { faAvatarText(displayName) }
}

struct FADeviceMe: Codable, Hashable {
    let deviceId: String
    let deviceName: String
    let familyId: String
    let familyName: String
    let members: [FADeviceMember]
    var dataEnabled: Bool?
}

struct FADeviceUnlock: Codable, Hashable {
    let unlockToken: String
    let expiresAt: String
}

struct FADeviceFinance: Codable {
    let month: String
    let report: FinancialHealthReport
    let familyStats: FamilyBillStats
}
