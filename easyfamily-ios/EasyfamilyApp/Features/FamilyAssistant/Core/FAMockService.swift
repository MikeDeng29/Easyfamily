import Foundation

/// In-memory stand-in for the family assistant backend (contract v1), used until the
/// endpoints land. It follows the rules Mike decided on 2026-12-04:
/// - lunch/dinner: as many dishes as people eating (soup counts as one), minimum 2;
///   breakfast always 2; nobody home → no dishes.
/// - next week is NOT_GENERATED until Sunday 15:00; "现在生成" runs it early and dishes added
///   before that count toward the meal's dish count.
/// - family-added dishes coexist with auto ones; any member may delete any dish; only auto
///   dishes can be swapped.
/// - likes: one per person, can be undone, each dish shows a count.
/// - after generation, headcount changes never change dishes by themselves; "按人数补菜"
///   (adjust) tops a meal up and can be undone.
@MainActor
final class FAMockService: FAService {
    static let shared = FAMockService()

    // MARK: - State

    private struct FamilyState {
        var family: FAFamily
        var members: [FAMember]
        var schedule: [String: (weekday: FAMealFlags, weekend: FAMealFlags)]
        var changes: [FAMealChange]
        var prefs: FAPreferences
        var devices: [FADevice]
        var invites: [FAInvite]
    }

    private struct MenuState {
        var status: MenuStatus
        /// date → meal → items
        var items: [String: [MealKind: [FAMenuItem]]]
        var adjustments: [String: [MealKind: FAMealAdjustment]]
        var generatedOnce: Bool
    }

    private let lock = NSLock()
    private let meName = "Mike"
    private var families: [String: FamilyState] = [:]
    private var familyOrder: [String] = []
    private var menus: [String: MenuState] = [:] // familyId|weekOf
    private var guestMenus: [String: FAWeekMenu] = [:]
    private var invitesToMe: [FAInvite] = []
    private var diet = FADiet(avoid: ["香菜"], allergies: [], consented: true)
    private var deleted: [String: (key: String, date: String, meal: MealKind, index: Int, item: FAMenuItem, at: Date)] = [:]
    private var swappedFrom: [String: FAMenuItem] = [:]
    private var adjustmentIndex: [String: (key: String, date: String, meal: MealKind)] = [:]
    private var pairings: [String: (secret: String, binding: FAPairingStatus?)] = [:]
    private var counter = 1000

    init() { seed() }

    // MARK: - Helpers

    private func pause(_ ms: UInt64 = 250) async { try? await Task.sleep(nanoseconds: ms * 1_000_000) }

    private func newId(_ prefix: String) -> String {
        counter += 1
        return prefix + String(counter)
    }

    private func sync<T>(_ body: () throws -> T) rethrows -> T {
        lock.lock(); defer { lock.unlock() }
        return try body()
    }

    private func online() throws {
        if FAServices.simulate == "offline" { throw FAError.offline }
    }

    private func defaultFamilyId() throws -> String {
        guard let id = familyOrder.first(where: { families[$0]?.family.isDefault == true }) ?? familyOrder.first else {
            throw FAError.code("FAMILY_NOT_FOUND", "还没有家庭")
        }
        return id
    }

    private func state(_ id: String?) throws -> FamilyState {
        let fid = try id ?? defaultFamilyId()
        guard let s = families[fid] else { throw FAError.code("FAMILY_NOT_FOUND", "找不到这个家庭") }
        return s
    }

    private func requireHead(_ id: String) throws {
        guard try state(id).family.iAmHead else { throw FAError.code("FAMILY_FORBIDDEN", "只有户主可以这样做") }
    }

    private func me(_ s: FamilyState) -> FAMember? { s.members.first { $0.isMe } }

    private func ref(_ s: FamilyState, _ memberId: String?) -> FAMemberRef {
        let m = s.members.first { $0.memberId == (memberId ?? s.family.myMemberId) }
        return FAMemberRef(memberId: m?.memberId ?? s.family.myMemberId, displayName: m?.displayName ?? meName)
    }

    private func refresh(_ fid: String) {
        guard var s = families[fid] else { return }
        s.family.memberCount = s.members.filter { $0.status == .active }.count
        s.family.pendingCount = s.members.filter { $0.status == .pending }.count
        s.family.headName = s.members.first { $0.isHead }?.displayName ?? s.family.headName
        if let mine = me(s) { s.family.myRole = mine.role }
        s.prefs.canEdit = s.family.iAmHead
        families[fid] = s
    }

    private func detail(_ s: FamilyState) -> FAFamilyDetail {
        FAFamilyDetail(familyId: s.family.familyId, name: s.family.name, myRole: s.family.myRole,
                       myMemberId: s.family.myMemberId, isDefault: s.family.isDefault, members: s.members)
    }

    private func key(_ fid: String, _ weekOf: String) -> String { "\(fid)|\(weekOf)" }

    private func weekOf(_ date: String) -> String {
        FACalendar.string(FACalendar.monday(of: FACalendar.date(date) ?? FACalendar.now()))
    }

    // MARK: - Seed

    private func seed() {
        let meId = "FMme"
        func member(_ id: String, _ name: String, _ rel: Relation?, _ age: AgeBand?, head: Bool = false, app: Bool = true,
                    pending: Bool = false, isMe: Bool = false) -> FAMember {
            FAMember(memberId: id, displayName: name, relation: rel, ageBand: age, role: head ? .head : .member,
                     status: pending ? .pending : .active, hasApp: app, isMe: isMe, phoneMasked: app ? "139****5678" : nil)
        }
        let weekdayHome = FAMealFlags(breakfast: true, lunch: false, dinner: true)
        let mine = FamilyState(
            family: FAFamily(familyId: "Fmine", name: "\(meName)的家", myRole: .head, myMemberId: meId, isDefault: true,
                             headName: meName, memberCount: 4, pendingCount: 1),
            members: [
                member(meId, meName, nil, .adult, head: true, isMe: true),
                member("FMmom", "妈妈", .spouse, .adult),
                member("FMkid", "小朋友", .child, .child, app: false),
                member("FMgma", "奶奶", .parent, .senior),
                member("FMgpa", "爷爷", .parent, .senior, pending: true),
            ],
            schedule: [meId: (weekdayHome, .all), "FMmom": (weekdayHome, .all), "FMkid": (weekdayHome, .all), "FMgma": (.all, .all)],
            changes: [],
            prefs: FAPreferences(city: "上海", cuisines: ["本帮菜", "江浙菜"], suggestedCity: nil, canEdit: true),
            devices: [FADevice(deviceId: "Dipad", deviceName: "客厅 iPad", boundAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(-86400 * 10)),
                               boundByName: meName, lastSeenAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(-3600)))],
            invites: [FAInvite(code: "inv-gpa", inviteUrl: "https://easyfamily.xin/join/inv-gpa", familyId: "Fmine", familyName: "\(meName)的家",
                               memberId: "FMgpa", displayName: "爷爷", inviterName: meName, phoneMasked: nil, status: "PENDING",
                               expiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(20 * 3600)))])
        let parents = FamilyState(
            family: FAFamily(familyId: "Fparents", name: "爸妈家", myRole: .member, myMemberId: "FMson", isDefault: false,
                             headName: "爸爸", memberCount: 3, pendingCount: 0),
            members: [
                member("FMdad", "爸爸", nil, .senior, head: true),
                member("FMpmom", "妈妈", nil, .senior),
                member("FMson", "儿子", .child, .adult, isMe: true),
            ],
            schedule: ["FMdad": (.all, .all), "FMpmom": (.all, .all),
                       "FMson": (FAMealFlags(breakfast: false, lunch: false, dinner: false), FAMealFlags(breakfast: false, lunch: true, dinner: true))],
            changes: [],
            prefs: FAPreferences(city: "杭州", cuisines: ["江浙菜", "清淡家常"], suggestedCity: nil, canEdit: false),
            devices: [], invites: [])
        families = [mine.family.familyId: mine, parents.family.familyId: parents]
        familyOrder = [mine.family.familyId, parents.family.familyId]
        invitesToMe = [FAInvite(code: "inv-wang", inviteUrl: nil, familyId: nil, familyName: "王家", memberId: nil, displayName: "外甥",
                                inviterName: "王阿姨", phoneMasked: "138****5621", status: "PENDING",
                                expiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(23 * 3600)))]

        let thisWeek = FACalendar.weekOf(offset: 0)
        let nextWeek = FACalendar.weekOf(offset: 1)

        // Guests this Saturday dinner (or next Saturday if the weekend has started), by 妈妈.
        var saturday = FACalendar.addDays(5, to: thisWeek)
        if FACalendar.isPast(day: saturday, meal: .dinner) { saturday = FACalendar.addDays(5, to: nextWeek) }
        families["Fmine"]?.changes = [
            FAMealChange(changeId: "MCguests", type: .guests, memberId: nil, memberName: nil, guestCount: 2,
                         startDate: saturday, endDate: saturday, meals: [.dinner], note: nil,
                         createdByMemberId: "FMmom", createdByName: "妈妈", canDelete: true),
            FAMealChange(changeId: "MCaway", type: .away, memberId: meId, memberName: meName, guestCount: nil,
                         startDate: FACalendar.addDays(1, to: nextWeek), endDate: FACalendar.addDays(2, to: nextWeek),
                         meals: [.breakfast, .dinner], note: "出差", createdByMemberId: meId, createdByName: meName, canDelete: true),
        ]

        // This week was generated last Sunday; Saturday's guest dinner was topped up.
        for fid in familyOrder {
            _ = generate(fid, thisWeek)
        }
        // Generation used the schedule only; the guests came later and were topped up.
        if weekOf(saturday) == thisWeek, var m = menus[key("Fmine", thisWeek)] {
            let s = families["Fmine"]!
            let base = baseHeadcount(s, date: saturday, meal: .dinner)
            var list = m.items[saturday]?[.dinner] ?? []
            list = Array(list.prefix(max(2, base)))
            let before = list.count
            list = fill(s, date: saturday, meal: .dinner, existing: list, to: headcount(s, date: saturday, meal: .dinner))
            let adjId = newId("MA")
            m.items[saturday, default: [:]][.dinner] = list
            m.adjustments[saturday, default: [:]][.dinner] = FAMealAdjustment(adjustmentId: adjId, headcount: list.count,
                                                                             addedItemIds: list.suffix(list.count - before).map(\.itemId))
            adjustmentIndex[adjId] = (key("Fmine", thisWeek), saturday, .dinner)
            menus[key("Fmine", thisWeek)] = m
        }
        // A dish 妈妈 added to Wednesday dinner, liked by two people.
        let wednesday = FACalendar.addDays(2, to: thisWeek)
        if var m = menus[key("Fmine", thisWeek)] {
            var item = manualItem(families["Fmine"]!, date: wednesday, meal: .dinner, name: "腌笃鲜", by: "FMmom")
            item.likedBy = [FAMemberRef(memberId: meId, displayName: meName), FAMemberRef(memberId: "FMgma", displayName: "奶奶")]
            m.items[wednesday, default: [:]][.dinner, default: []].insert(item, at: 0)
            menus[key("Fmine", thisWeek)] = m
        }
        // Next week: not generated yet; Mike already added a dish for Saturday dinner.
        let nextSaturday = FACalendar.addDays(5, to: nextWeek)
        var pending = MenuState(status: .notGenerated, items: [:], adjustments: [:], generatedOnce: false)
        pending.items[nextSaturday] = [.dinner: [manualItem(families["Fmine"]!, date: nextSaturday, meal: .dinner, name: "清蒸大闸蟹", by: meId)]]
        menus[key("Fmine", nextWeek)] = pending
    }

    // MARK: - Dish pools

    private struct PoolDish { let name: String; let reason: String?; let category: String; let minutes: Int }

    private static func pool(_ category: String, _ raw: [String]) -> [PoolDish] {
        raw.enumerated().map { i, r in
            let p = r.split(separator: "|").map(String.init)
            return PoolDish(name: p[0], reason: p.count > 1 ? p[1] : nil, category: category, minutes: 10 + (i * 7) % 30)
        }
    }

    private let breakfastPool = pool("STAPLE", ["菜肉馄饨", "豆浆", "粢饭团", "牛奶", "小笼包", "小米粥", "鸡蛋饼", "生煎包|本地", "葱油拌面|本地",
                                                "酒酿圆子", "葱油饼", "山药小米粥", "菜包", "白粥", "茶叶蛋", "小馄饨", "油条", "烧卖"])
    private let meatPool = pool("MEAT", ["番茄炒蛋", "清蒸鲈鱼", "白斩鸡|本地", "肉末蒸蛋", "虾仁豆腐羹|本地", "清蒸鳕鱼", "萝卜炖牛腩",
                                         "蟹粉豆腐|本地", "冬笋鸡丝羹|时令", "雪菜黄鱼|本地", "油爆虾|本地", "韭黄炒蛋", "砂锅鱼头豆腐",
                                         "红烧鸡翅", "本帮红烧肉|本地", "清炒虾仁", "红烧带鱼", "冬笋炒鸡片|时令", "清蒸鲳鱼",
                                         "本帮熏鱼|本地", "红烧狮子头|本地", "白切鸡", "葱烤鲫鱼|本地", "白切羊肉", "肉末豆腐"])
    private let vegPool = pool("VEG", ["清炒草头|时令", "香干马兰头|本地", "蒜蓉西兰花", "炒青菜", "家常豆腐", "清炒塔菜|时令", "蒜蓉菠菜",
                                       "油焖茭白", "清炒鸡毛菜", "炒豆苗", "凉拌木耳", "蒜蓉生菜", "油焖笋|时令", "糖醋藕片", "炒芥蓝",
                                       "清炒荷兰豆", "拌三丝", "素鸡", "蚝油生菜", "香菇菜心", "白灼菜心", "黄芽菜炖粉丝|时令", "香菜拌豆腐"])
    private let soupPool = pool("SOUP", ["冬瓜海带汤", "番茄蛋汤", "冬瓜虾皮汤", "番茄豆腐汤", "番茄土豆汤", "腐竹青菜汤", "菌菇鸡汤",
                                         "萝卜丝鲫鱼汤", "山药鸡汤", "紫菜虾皮汤", "鸡毛菜汤", "萝卜汤", "菌菇汤"])

    private func hash(_ s: String) -> Int {
        var h: UInt64 = 1469598103934665603
        for b in s.utf8 { h = (h ^ UInt64(b)) &* 1099511628211 }
        return Int(h % 1_000_003)
    }

    private func avoided(_ name: String) -> Bool {
        (diet.avoid + diet.allergies).contains { !$0.isEmpty && name.contains($0) }
    }

    private func pick(_ pool: [PoolDish], seed: String, excluding: Set<String>) -> PoolDish {
        let ok = pool.filter { !excluding.contains($0.name) && !avoided($0.name) }
        let list = ok.isEmpty ? pool : ok
        return list[hash(seed) % list.count]
    }

    private func autoItem(_ p: PoolDish, date: String, meal: MealKind, seed: String) -> FAMenuItem {
        let likes = hash(seed + "likes") % 4
        let likers = [FAMemberRef(memberId: "FMmom", displayName: "妈妈"), FAMemberRef(memberId: "FMgma", displayName: "奶奶"),
                      FAMemberRef(memberId: "FMkid", displayName: "小朋友")]
        return FAMenuItem(itemId: newId("MI"), date: date, mealType: meal, dishName: p.name, category: p.category,
                          cookMinutes: p.minutes, reason: p.reason, source: .auto, addedBy: nil,
                          likeCount: 0, likedByMe: false, likedBy: Array(likers.prefix(likes == 3 ? 0 : likes)),
                          canSwap: true, canDelete: true, previousDishName: nil)
    }

    private func manualItem(_ s: FamilyState, date: String, meal: MealKind, name: String, by memberId: String?) -> FAMenuItem {
        FAMenuItem(itemId: newId("MI"), date: date, mealType: meal, dishName: name, category: nil, cookMinutes: nil, reason: nil,
                   source: .manual, addedBy: ref(s, memberId), likeCount: 0, likedByMe: false, likedBy: [],
                   canSwap: false, canDelete: true, previousDishName: nil)
    }

    private func soupNames() -> Set<String> { Set(soupPool.map(\.name)) }

    /// Fills a meal with auto dishes up to the target count: one soup from 3 dishes up, the rest
    /// alternating meat and vegetables.
    private func fill(_ s: FamilyState, date: String, meal: MealKind, existing: [FAMenuItem], to people: Int) -> [FAMenuItem] {
        let target = targetCount(meal, people)
        var result = existing
        var used = Set(existing.map(\.dishName))
        let seed = "\(s.prefs.city)-\(date)-\(meal.rawValue)"
        var i = 0
        while result.count < target {
            let p: PoolDish
            if meal == .breakfast {
                p = pick(breakfastPool, seed: "\(seed)-b\(i)", excluding: used)
            } else {
                let hasSoup = result.contains { soupNames().contains($0.dishName) }
                if target >= 3 && !hasSoup && result.count == target - 1 { p = pick(soupPool, seed: "\(seed)-s\(i)", excluding: used) }
                else if result.count % 2 == 0 { p = pick(meatPool, seed: "\(seed)-m\(i)", excluding: used) }
                else { p = pick(vegPool, seed: "\(seed)-v\(i)", excluding: used) }
            }
            used.insert(p.name)
            result.append(autoItem(p, date: date, meal: meal, seed: "\(seed)-\(i)"))
            i += 1
        }
        return result
    }

    private func targetCount(_ meal: MealKind, _ people: Int) -> Int {
        if people <= 0 { return 0 }
        return meal == .breakfast ? 2 : max(2, people)
    }

    // MARK: - Headcount

    private func baseHeadcount(_ s: FamilyState, date: String, meal: MealKind) -> Int {
        let weekend = FACalendar.isWeekend(date)
        return s.members.filter { $0.status == .active }.filter { m in
            let flags = s.schedule[m.memberId] ?? (.all, .all)
            return (weekend ? flags.weekend : flags.weekday)[meal]
        }.count
    }

    private func headcount(_ s: FamilyState, date: String, meal: MealKind) -> Int {
        var n = baseHeadcount(s, date: date, meal: meal)
        for c in s.changes where c.covers(date: date, meal: meal) { n += c.delta }
        return max(0, n)
    }

    // MARK: - Menu

    private func season(_ city: String, _ weekOf: String) -> String {
        let month = FACalendar.date(weekOf).map { FACalendar.calendar.component(.month, from: $0) } ?? 12
        switch month {
        case 12, 1, 2: return "初冬 · \(city)时令 · 冬笋、塔菜、草头、黄芽菜；天气湿冷，多安排热汤。"
        case 3, 4, 5: return "春季 · \(city)时令 · 春笋、马兰头、蚕豆、荠菜；口味清淡些。"
        case 6, 7, 8: return "盛夏 · \(city)时令 · 冬瓜、丝瓜、毛豆、茭白；多安排清爽的菜和汤。"
        default: return "秋季 · \(city)时令 · 大闸蟹、芋艿、山药、莲藕；适合温润滋补。"
        }
    }

    @discardableResult
    private func generate(_ fid: String, _ week: String) -> MenuState {
        let s = families[fid]!
        var m = menus[key(fid, week)] ?? MenuState(status: .notGenerated, items: [:], adjustments: [:], generatedOnce: false)
        for date in FACalendar.days(ofWeek: week) {
            for meal in MealKind.allCases {
                let manual = m.items[date]?[meal] ?? []
                let people = headcount(s, date: date, meal: meal)
                m.items[date, default: [:]][meal] = people == 0 ? manual : fill(s, date: date, meal: meal, existing: manual, to: people)
            }
        }
        m.status = .generated
        m.generatedOnce = true
        menus[key(fid, week)] = m
        return m
    }

    private func menuState(_ fid: String, _ week: String) -> MenuState {
        if var m = menus[key(fid, week)] {
            if m.status == .notGenerated, let at = FACalendar.generationTime(forWeek: week), FACalendar.now() >= at {
                m = generate(fid, week)
            }
            return m
        }
        let thisWeek = FACalendar.weekOf(offset: 0)
        if week <= thisWeek || (FACalendar.generationTime(forWeek: week).map { FACalendar.now() >= $0 } ?? false) {
            return generate(fid, week)
        }
        let m = MenuState(status: .notGenerated, items: [:], adjustments: [:], generatedOnce: false)
        menus[key(fid, week)] = m
        return m
    }

    private func render(_ fid: String, _ week: String, actingMemberId: String? = nil) -> FAWeekMenu {
        let s = families[fid]!
        let m = menuState(fid, week)
        let viewer = actingMemberId ?? s.family.myMemberId
        let thisWeek = FACalendar.weekOf(offset: 0)
        let nextWeek = FACalendar.weekOf(offset: 1)
        let days = FACalendar.days(ofWeek: week).map { date in
            FAMenuDay(date: date, dayLabel: FACalendar.weekdayLabel(date, relative: false), keyVegetables: nil,
                      meals: MealKind.allCases.map { meal in
                          let people = headcount(s, date: date, meal: meal)
                          let items = (m.items[date]?[meal] ?? []).map { item -> FAMenuItem in
                              var i = item
                              i.likeCount = item.likedBy?.count ?? 0
                              i.likedByMe = item.likedBy?.contains { $0.memberId == viewer } ?? false
                              if actingMemberId != nil { i.canDelete = false; i.canSwap = false }
                              return i
                          }
                          return FAMenuMeal(mealType: meal, headcount: people, targetDishCount: targetCount(meal, people),
                                            isPast: FACalendar.isPast(day: date, meal: meal), items: items,
                                            adjustment: m.adjustments[date]?[meal])
                      })
        }
        return FAWeekMenu(familyId: fid, familyName: s.family.name, weekOf: week, city: s.prefs.city, cuisines: s.prefs.cuisines,
                          status: m.status,
                          scheduledGenerateAt: FACalendar.generationTime(forWeek: week).map(FACalendar.formatLocal),
                          canGenerateNow: m.status != .generated && (week == thisWeek || week == nextWeek),
                          seasonTip: season(s.prefs.city, week), days: days)
    }

    private func findItem(_ itemId: String) -> (fid: String, key: String, date: String, meal: MealKind, index: Int)? {
        for (k, m) in menus {
            for (date, meals) in m.items {
                for (meal, list) in meals {
                    if let i = list.firstIndex(where: { $0.itemId == itemId }) {
                        return (String(k.split(separator: "|")[0]), k, date, meal, i)
                    }
                }
            }
        }
        return nil
    }

    private func renderedItem(_ itemId: String, actingMemberId: String? = nil) throws -> FAMenuItem {
        guard let loc = findItem(itemId) else { throw FAError.code("BIZ_ERROR", "这道菜已经不在菜单里了") }
        let menu = render(loc.fid, weekOf(loc.date), actingMemberId: actingMemberId)
        guard let item = menu.item(itemId) else { throw FAError.code("BIZ_ERROR", "这道菜已经不在菜单里了") }
        return item
    }

    // MARK: - 1. Families

    func families() async throws -> [FAFamily] {
        await pause()
        return sync { familyOrder.compactMap { families[$0]?.family } }
    }

    func familyDetail(_ familyId: String) async throws -> FAFamilyDetail {
        await pause()
        return try sync { detail(try state(familyId == "current" ? nil : familyId)) }
    }

    func createFamily(name: String) async throws -> FAFamilyDetail {
        await pause()
        let n = name.trimmingCharacters(in: .whitespaces)
        guard (1...20).contains(n.count) else { throw FAError.code("INVALID_PARAM", "家庭名称 1–20 个字") }
        return sync {
            let fid = newId("F"), mid = newId("FM")
            let s = FamilyState(
                family: FAFamily(familyId: fid, name: n, myRole: .head, myMemberId: mid, isDefault: false, headName: meName, memberCount: 1, pendingCount: 0),
                members: [FAMember(memberId: mid, displayName: meName, relation: nil, ageBand: .adult, role: .head, status: .active, hasApp: true, isMe: true, phoneMasked: nil)],
                schedule: [:], changes: [], prefs: FAPreferences(city: "上海", cuisines: [], suggestedCity: nil, canEdit: true), devices: [], invites: [])
            families[fid] = s
            familyOrder.append(fid)
            return detail(s)
        }
    }

    func setDefaultFamily(_ familyId: String) async throws -> [FAFamily] {
        await pause()
        return try sync {
            _ = try state(familyId)
            for id in familyOrder { families[id]?.family.isDefault = (id == familyId) }
            return familyOrder.compactMap { families[$0]?.family }
        }
    }

    func renameFamily(_ familyId: String, name: String) async throws -> FAFamilyDetail {
        await pause()
        let n = name.trimmingCharacters(in: .whitespaces)
        guard (1...20).contains(n.count) else { throw FAError.code("INVALID_PARAM", "家庭名称 1–20 个字") }
        return try sync {
            try requireHead(familyId)
            families[familyId]?.family.name = n
            return detail(families[familyId]!)
        }
    }

    func transferHead(_ familyId: String, to memberId: String) async throws {
        await pause()
        try sync {
            try requireHead(familyId)
            var s = families[familyId]!
            guard let i = s.members.firstIndex(where: { $0.memberId == memberId }), s.members[i].status == .active, s.members[i].hasApp else {
                throw FAError.code("FAMILY_INVALID", "只能转给已加入、用 App 的家人")
            }
            for j in s.members.indices { s.members[j].role = (j == i) ? .head : .member }
            families[familyId] = s
            refresh(familyId)
        }
    }

    func leaveFamily(_ familyId: String) async throws {
        await pause()
        try sync {
            let s = try state(familyId)
            if s.family.iAmHead { throw FAError.code("FAMILY_INVALID", "户主要先把户主转给别人才能退出") }
            families[familyId] = nil
            familyOrder.removeAll { $0 == familyId }
            if s.family.isDefault, let own = familyOrder.first(where: { families[$0]?.family.iAmHead == true }) ?? familyOrder.first {
                families[own]?.family.isDefault = true
            }
        }
    }

    func addOfflineMember(_ familyId: String, displayName: String, relation: Relation?, ageBand: AgeBand?, guardianConsent: Bool) async throws -> FAMember {
        await pause()
        let n = displayName.trimmingCharacters(in: .whitespaces)
        guard (1...10).contains(n.count) else { throw FAError.code("INVALID_PARAM", "称呼 1–10 个字") }
        if ageBand?.isMinor == true && !guardianConsent {
            throw FAError.code("FAMILY_INVALID", "未满 18 岁的孩子，只能由父母添加")
        }
        return try sync {
            try requireHead(familyId)
            let m = FAMember(memberId: newId("FM"), displayName: n, relation: relation, ageBand: ageBand, role: .member,
                             status: .active, hasApp: false, isMe: false, phoneMasked: nil)
            families[familyId]?.members.append(m)
            families[familyId]?.schedule[m.memberId] = (.all, .all)
            refresh(familyId)
            return m
        }
    }

    func removeMember(_ familyId: String, memberId: String) async throws {
        await pause()
        try sync {
            try requireHead(familyId)
            guard let m = families[familyId]?.members.first(where: { $0.memberId == memberId }) else { return }
            if m.isHead { throw FAError.code("FAMILY_INVALID", "不能移除户主") }
            families[familyId]?.members.removeAll { $0.memberId == memberId }
            families[familyId]?.invites.removeAll { $0.memberId == memberId }
            families[familyId]?.schedule[memberId] = nil
            refresh(familyId)
        }
    }

    // MARK: - 2. Invites

    private func makeInvite(_ s: FamilyState, memberId: String, displayName: String) -> FAInvite {
        let code = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
        return FAInvite(code: code, inviteUrl: "https://easyfamily.xin/join/\(code)", familyId: s.family.familyId, familyName: s.family.name,
                        memberId: memberId, displayName: displayName, inviterName: me(s)?.displayName ?? meName, phoneMasked: nil,
                        status: "PENDING", expiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(24 * 3600)))
    }

    func createInvite(_ familyId: String, displayName: String, relation: Relation?) async throws -> FAInvite {
        await pause()
        let n = displayName.trimmingCharacters(in: .whitespaces)
        guard (1...10).contains(n.count) else { throw FAError.code("INVALID_PARAM", "称呼 1–10 个字") }
        return try sync {
            try requireHead(familyId)
            let m = FAMember(memberId: newId("FM"), displayName: n, relation: relation, ageBand: nil, role: .member,
                             status: .pending, hasApp: true, isMe: false, phoneMasked: nil)
            families[familyId]?.members.append(m)
            let inv = makeInvite(families[familyId]!, memberId: m.memberId, displayName: n)
            families[familyId]?.invites.append(inv)
            refresh(familyId)
            return inv
        }
    }

    func resendInvite(_ familyId: String, memberId: String) async throws -> FAInvite {
        await pause()
        return try sync {
            try requireHead(familyId)
            guard let m = families[familyId]?.members.first(where: { $0.memberId == memberId }) else {
                throw FAError.code("BIZ_ERROR", "成员不存在")
            }
            families[familyId]?.invites.removeAll { $0.memberId == memberId }
            let inv = makeInvite(families[familyId]!, memberId: memberId, displayName: m.displayName)
            families[familyId]?.invites.append(inv)
            return inv
        }
    }

    func familyInvites(_ familyId: String) async throws -> [FAInvite] {
        await pause()
        return try sync { try state(familyId).invites }
    }

    func revokeInvite(_ familyId: String, code: String) async throws {
        await pause()
        try sync {
            try requireHead(familyId)
            guard let inv = families[familyId]?.invites.first(where: { $0.code == code }) else { return }
            families[familyId]?.invites.removeAll { $0.code == code }
            families[familyId]?.members.removeAll { $0.memberId == inv.memberId && $0.status == .pending }
            refresh(familyId)
        }
    }

    func myInvites() async throws -> [FAInvite] {
        await pause()
        return sync { invitesToMe.filter { (FACalendar.parseLocal($0.expiresAt) ?? .distantFuture) > FACalendar.now() } }
    }

    func invitePreview(code: String) async throws -> FAInvite {
        await pause()
        if let inv = invitesToMe.first(where: { $0.code == code }) { return inv }
        // Any other code: pretend it is a fresh invite from 王阿姨, so links can be tried in the Simulator.
        let inv = FAInvite(code: code, inviteUrl: nil, familyId: nil, familyName: "王家", memberId: nil, displayName: "外甥",
                           inviterName: "王阿姨", phoneMasked: nil, status: "PENDING",
                           expiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(23 * 3600)))
        invitesToMe.append(inv)
        return inv
    }

    func acceptInvite(code: String, setDefault: Bool) async throws -> FAFamilyDetail {
        await pause()
        return try sync {
            guard let inv = invitesToMe.first(where: { $0.code == code }) else { throw FAError.code("INVITE_INVALID", "邀请已过期或已经用过了") }
            invitesToMe.removeAll { $0.code == code }
            let fid = newId("F"), mid = newId("FM"), hid = newId("FM")
            let s = FamilyState(
                family: FAFamily(familyId: fid, name: inv.familyName, myRole: .member, myMemberId: mid, isDefault: false,
                                 headName: inv.inviterName, memberCount: 2, pendingCount: 0),
                members: [FAMember(memberId: hid, displayName: inv.inviterName, relation: nil, ageBand: .adult, role: .head, status: .active, hasApp: true, isMe: false, phoneMasked: nil),
                          FAMember(memberId: mid, displayName: inv.displayName, relation: nil, ageBand: .adult, role: .member, status: .active, hasApp: true, isMe: true, phoneMasked: nil)],
                schedule: [:], changes: [], prefs: FAPreferences(city: "上海", cuisines: [], suggestedCity: nil, canEdit: false), devices: [], invites: [])
            families[fid] = s
            familyOrder.append(fid)
            if setDefault { for id in familyOrder { families[id]?.family.isDefault = (id == fid) } }
            return detail(families[fid]!)
        }
    }

    func declineInvite(code: String) async throws {
        await pause()
        sync { invitesToMe.removeAll { $0.code == code } }
    }

    // MARK: - 3. Diet

    func myDiet() async throws -> FADiet {
        await pause()
        return sync { diet }
    }

    func updateMyDiet(avoid: [String], allergies: [String], consent: Bool) async throws -> FADiet {
        await pause()
        let clean = { (list: [String]) in list.map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty } }
        let a = clean(avoid), b = clean(allergies)
        guard (a + b).allSatisfy({ $0.count <= 10 }), a.count <= 20, b.count <= 20 else {
            throw FAError.code("INVALID_PARAM", "每项最多 10 个字，最多 20 项")
        }
        return try sync {
            if diet.consented != true && !(a + b).isEmpty && !consent {
                throw FAError.code("DIET_CONSENT_REQUIRED", "保存忌口和过敏前，需要先同意")
            }
            diet = FADiet(avoid: a, allergies: b, consented: (diet.consented ?? false) || consent)
            return diet
        }
    }

    // MARK: - 4. Menu settings

    func preferences(_ familyId: String) async throws -> FAPreferences {
        await pause()
        return try sync { try state(familyId).prefs }
    }

    func updatePreferences(_ familyId: String, city: String, cuisines: [String]) async throws -> FAPreferences {
        await pause()
        let c = city.replacingOccurrences(of: "市", with: "").trimmingCharacters(in: .whitespaces)
        guard (2...10).contains(c.count) else { throw FAError.code("INVALID_PARAM", "城市名 2–10 个字") }
        guard cuisines.count <= 5 else { throw FAError.code("INVALID_PARAM", "菜系最多选 5 个") }
        return try sync {
            try requireHead(familyId)
            families[familyId]?.prefs.city = c
            families[familyId]?.prefs.cuisines = cuisines
            families[familyId]?.prefs.suggestedCity = nil
            return families[familyId]!.prefs
        }
    }

    func cities() async throws -> [String] {
        ["上海", "北京", "杭州", "苏州", "南京", "广州", "深圳", "成都", "重庆", "武汉", "长沙", "西安", "天津", "青岛", "厦门"]
    }

    func schedule(_ familyId: String) async throws -> [FAScheduleMember] {
        await pause()
        return try sync {
            let s = try state(familyId)
            return s.members.filter { $0.status == .active }.map { m in
                let f = s.schedule[m.memberId] ?? (.all, .all)
                let canEdit = m.isMe || s.family.iAmHead
                return FAScheduleMember(memberId: m.memberId, displayName: m.displayName, canEdit: canEdit, weekday: f.weekday, weekend: f.weekend)
            }
        }
    }

    func updateSchedule(_ familyId: String, memberId: String, weekday: FAMealFlags, weekend: FAMealFlags) async throws {
        await pause(120)
        try sync {
            let s = try state(familyId)
            guard s.family.iAmHead || s.members.first(where: { $0.memberId == memberId })?.isMe == true else {
                throw FAError.code("FAMILY_FORBIDDEN", "只能改自己的安排")
            }
            families[familyId]?.schedule[memberId] = (weekday, weekend)
        }
    }

    func mealChanges(_ familyId: String, from: String, to: String) async throws -> [FAMealChange] {
        await pause()
        return try sync {
            try state(familyId).changes.filter { $0.endDate >= from && $0.startDate <= to }.sorted { $0.startDate < $1.startDate }
        }
    }

    func createMealChange(_ familyId: String, _ r: FAMealChangeRequest) async throws -> FAMealChangeResult {
        await pause()
        try online()
        guard !r.meals.isEmpty, r.startDate <= r.endDate else { throw FAError.code("INVALID_PARAM", "请选好日期和哪几餐") }
        if r.type == .guests && !(1...30).contains(r.guestCount ?? 0) { throw FAError.code("INVALID_PARAM", "客人 1–30 位") }
        if r.type != .guests && r.memberId == nil { throw FAError.code("INVALID_PARAM", "请选家人") }
        let allPast = FACalendar.days(from: r.startDate, to: r.endDate).allSatisfy { d in r.meals.allSatisfy { FACalendar.isPast(day: d, meal: $0) } }
        if allPast { throw FAError.code("MEAL_PAST", "这几餐已经过去了，不能再改") }
        return try sync {
            var s = try state(familyId)
            let mine = me(s)
            let change = FAMealChange(changeId: newId("MC"), type: r.type, memberId: r.memberId,
                                      memberName: s.members.first { $0.memberId == r.memberId }?.displayName,
                                      guestCount: r.type == .guests ? r.guestCount : nil, startDate: r.startDate, endDate: r.endDate,
                                      meals: r.meals, note: r.note, createdByMemberId: mine?.memberId, createdByName: mine?.displayName, canDelete: true)
            s.changes.append(change)
            families[familyId] = s
            var affected: [FAAffectedMeal] = []
            for d in FACalendar.days(from: r.startDate, to: r.endDate) {
                for meal in r.meals where !FACalendar.isPast(day: d, meal: meal) {
                    let n = headcount(s, date: d, meal: meal)
                    let current = menus[key(familyId, weekOf(d))]?.items[d]?[meal]?.count ?? 0
                    affected.append(FAAffectedMeal(date: d, mealType: meal, headcount: n, targetDishCount: targetCount(meal, n), currentDishCount: current))
                }
            }
            return FAMealChangeResult(change: change, affectedMeals: affected)
        }
    }

    func deleteMealChange(_ familyId: String, changeId: String) async throws {
        await pause()
        sync { families[familyId]?.changes.removeAll { $0.changeId == changeId } }
    }

    // MARK: - 5. Weekly menu

    func weekMenu(familyId: String?, weekOf week: String) async throws -> FAWeekMenu {
        await pause()
        try online()
        return try sync { render(try state(familyId).family.familyId, weekOf(week)) }
    }

    func generateWeek(familyId: String?, weekOf week: String) async throws -> FAWeekMenu {
        try online()
        let fid = try sync { try state(familyId).family.familyId }
        await pause(1800)
        return try sync {
            let wk = weekOf(week)
            guard wk == FACalendar.weekOf(offset: 0) || wk == FACalendar.weekOf(offset: 1) else {
                throw FAError.code("INVALID_PARAM", "只能生成本周或下周")
            }
            if FAServices.simulate == "fail" {
                var m = menuState(fid, wk)
                m.status = .failed
                menus[key(fid, wk)] = m
                throw FAError.code("MENU_GENERATE_FAILED", "下周菜单没排好")
            }
            if menuState(fid, wk).status != .generated { generate(fid, wk) }
            return render(fid, wk)
        }
    }

    func addItem(familyId: String?, date: String, meal: MealKind, dishName: String, actingMemberId: String?) async throws -> FAMenuItem {
        await pause()
        try online()
        let n = dishName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...30).contains(n.count) else { throw FAError.code("INVALID_PARAM", "菜名 1–30 个字") }
        return try sync {
            let s = try state(familyId)
            let fid = s.family.familyId
            let k = key(fid, weekOf(date))
            var m = menuState(fid, weekOf(date))
            let item = manualItem(s, date: date, meal: meal, name: n, by: actingMemberId)
            m.items[date, default: [:]][meal, default: []].append(item)
            menus[k] = m
            return item
        }
    }

    func deleteItem(_ itemId: String) async throws -> FADeleteResult {
        await pause()
        try online()
        return try sync {
            guard let loc = findItem(itemId), var m = menus[loc.key] else { throw FAError.code("BIZ_ERROR", "这道菜已经不在菜单里了") }
            let item = m.items[loc.date]![loc.meal]!.remove(at: loc.index)
            menus[loc.key] = m
            deleted[itemId] = (loc.key, loc.date, loc.meal, loc.index, item, FACalendar.now())
            return FADeleteResult(undoToken: itemId, undoExpiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(600)))
        }
    }

    func restoreItem(_ itemId: String) async throws -> FAMenuItem {
        await pause()
        return try sync {
            guard let d = deleted.removeValue(forKey: itemId) else { throw FAError.code("BIZ_ERROR", "这道菜找不到了") }
            guard FACalendar.now().timeIntervalSince(d.at) < 600 else { throw FAError.code("MENU_UNDO_EXPIRED", "已经超过 10 分钟，不能撤销了") }
            var m = menus[d.key]!
            var list = m.items[d.date]?[d.meal] ?? []
            list.insert(d.item, at: min(d.index, list.count))
            m.items[d.date, default: [:]][d.meal] = list
            menus[d.key] = m
            return try renderedItem(itemId)
        }
    }

    func swapItem(_ itemId: String) async throws -> FAMenuItem {
        await pause()
        try online()
        return try sync {
            guard let loc = findItem(itemId), var m = menus[loc.key] else { throw FAError.code("BIZ_ERROR", "这道菜已经不在菜单里了") }
            let old = m.items[loc.date]![loc.meal]![loc.index]
            guard old.source == .auto else { throw FAError.code("MENU_SWAP_NOT_ALLOWED", "家人加的菜只能移出，不能换一道") }
            let used = Set((m.items[loc.date] ?? [:]).values.flatMap { $0 }.map(\.dishName))
            let pool: [PoolDish]
            switch old.category {
            case "SOUP": pool = soupPool
            case "VEG": pool = vegPool
            case "STAPLE": pool = breakfastPool
            default: pool = meatPool
            }
            let p = pick(pool, seed: "swap-\(itemId)-\(counter)", excluding: used)
            counter += 1
            var fresh = old
            fresh.dishName = p.name
            fresh.reason = p.reason
            fresh.cookMinutes = p.minutes
            fresh.likedBy = []
            fresh.previousDishName = old.dishName
            if swappedFrom[itemId] == nil { swappedFrom[itemId] = old }
            m.items[loc.date]![loc.meal]![loc.index] = fresh
            menus[loc.key] = m
            return try renderedItem(itemId)
        }
    }

    func undoSwap(_ itemId: String) async throws -> FAMenuItem {
        await pause()
        return try sync {
            guard let loc = findItem(itemId), var m = menus[loc.key], let old = swappedFrom.removeValue(forKey: itemId) else {
                throw FAError.code("BIZ_ERROR", "没有可以撤销的换菜")
            }
            m.items[loc.date]![loc.meal]![loc.index] = old
            menus[loc.key] = m
            return try renderedItem(itemId)
        }
    }

    func adjustMeal(familyId: String?, date: String, meal: MealKind) async throws -> FAAdjustResult {
        await pause()
        try online()
        if FACalendar.isPast(day: date, meal: meal) { throw FAError.code("MEAL_PAST", "这餐已经过去了") }
        return try sync {
            let s = try state(familyId)
            let fid = s.family.familyId
            let k = key(fid, weekOf(date))
            var m = menuState(fid, weekOf(date))
            let people = headcount(s, date: date, meal: meal)
            let existing = m.items[date]?[meal] ?? []
            let filled = fill(s, date: date, meal: meal, existing: existing, to: people)
            let added = Array(filled.dropFirst(existing.count))
            guard !added.isEmpty else { return FAAdjustResult(adjustmentId: nil, headcount: people, addedItems: []) }
            let adjId = newId("MA")
            m.items[date, default: [:]][meal] = filled
            m.adjustments[date, default: [:]][meal] = FAMealAdjustment(adjustmentId: adjId, headcount: people, addedItemIds: added.map(\.itemId))
            menus[k] = m
            adjustmentIndex[adjId] = (k, date, meal)
            return FAAdjustResult(adjustmentId: adjId, headcount: people, addedItems: added)
        }
    }

    func undoAdjustment(_ adjustmentId: String) async throws {
        await pause()
        sync {
            guard let loc = adjustmentIndex.removeValue(forKey: adjustmentId), var m = menus[loc.key],
                  let adj = m.adjustments[loc.date]?[loc.meal] else { return }
            m.items[loc.date]?[loc.meal]?.removeAll { adj.addedItemIds.contains($0.itemId) }
            m.adjustments[loc.date]?[loc.meal] = nil
            menus[loc.key] = m
        }
    }

    func setLike(_ itemId: String, liked: Bool, actingMemberId: String?) async throws -> FAMenuItem {
        await pause(120)
        try online()
        return try sync {
            guard let loc = findItem(itemId), var m = menus[loc.key], let s = families[loc.fid] else {
                throw FAError.code("BIZ_ERROR", "这道菜已经不在菜单里了")
            }
            let who = ref(s, actingMemberId)
            var item = m.items[loc.date]![loc.meal]![loc.index]
            var likers = item.likedBy ?? []
            likers.removeAll { $0.memberId == who.memberId }
            if liked { likers.append(who) }
            item.likedBy = likers
            m.items[loc.date]![loc.meal]![loc.index] = item
            menus[loc.key] = m
            return try renderedItem(itemId, actingMemberId: actingMemberId)
        }
    }

    func itemDetail(_ itemId: String) async throws -> FADishDetail {
        await pause()
        return try sync {
            guard let loc = findItem(itemId), let s = families[loc.fid] else { throw FAError.code("BIZ_ERROR", "这道菜已经不在菜单里了") }
            let item = try renderedItem(itemId)
            let servings = max(1, headcount(s, date: loc.date, meal: loc.meal))
            let main = item.category == "VEG" ? "时令蔬菜" : item.category == "SOUP" ? "汤料" : "主料"
            return FADishDetail(
                item: item, servings: servings,
                ingredients: [.init(name: main, quantity: "\((item.category == "VEG" ? 150 : 60) * servings) 克"),
                              .init(name: "配菜", quantity: "\(50 * servings) 克"),
                              .init(name: "姜葱", quantity: "适量"), .init(name: "盐", quantity: "少许")],
                steps: ["\(main)洗净切好，用少许盐抓匀。", "热锅少油，下姜葱炒香，再下\(main)。", "加入配菜翻炒或加水煮开，调味出锅。"])
        }
    }

    // MARK: - 6. Guest

    func guestMenu(city: String, weekOf week: String) async throws -> FAWeekMenu {
        await pause()
        try online()
        return sync {
            let wk = weekOf(week)
            let k = "\(city)|\(wk)"
            if let m = guestMenus[k] { return m }
            let fake = FamilyState(family: FAFamily(familyId: "", name: "", myRole: .member, myMemberId: "", isDefault: false, headName: "", memberCount: 3, pendingCount: 0),
                                   members: [], schedule: [:], changes: [],
                                   prefs: FAPreferences(city: city, cuisines: [], suggestedCity: nil, canEdit: false), devices: [], invites: [])
            let days = FACalendar.days(ofWeek: wk).map { date in
                FAMenuDay(date: date, dayLabel: FACalendar.weekdayLabel(date, relative: false), keyVegetables: nil,
                          meals: MealKind.allCases.map { meal in
                              let items = fill(fake, date: date, meal: meal, existing: [], to: 3).map { item -> FAMenuItem in
                                  var i = item
                                  i.likedBy = []; i.canSwap = false; i.canDelete = false
                                  return i
                              }
                              return FAMenuMeal(mealType: meal, headcount: 3, targetDishCount: targetCount(meal, 3),
                                                isPast: FACalendar.isPast(day: date, meal: meal), items: items, adjustment: nil)
                          })
            }
            let m = FAWeekMenu(familyId: nil, familyName: nil, weekOf: wk, city: city, cuisines: nil, status: .generated,
                               scheduledGenerateAt: nil, canGenerateNow: false, seasonTip: season(city, wk), days: days)
            guestMenus[k] = m
            return m
        }
    }

    // MARK: - 7. Devices

    func devices(_ familyId: String) async throws -> [FADevice] {
        await pause()
        return try sync { try state(familyId).devices }
    }

    func bindDevice(_ familyId: String, pairingCode: String) async throws -> FADevice {
        await pause()
        let code = pairingCode.filter(\.isNumber)
        return try sync {
            try requireHead(familyId)
            guard code.count == 6 else { throw FAError.code("DEVICE_PAIRING_INVALID", "请输入 iPad 上显示的 6 位数字") }
            let s = families[familyId]!
            let device = FADevice(deviceId: newId("D"), deviceName: "家庭 iPad", boundAt: FACalendar.formatLocal(FACalendar.now()),
                                  boundByName: me(s)?.displayName, lastSeenAt: nil)
            families[familyId]?.devices.append(device)
            // In the mock, the iPad and the phone share this process only in demos; remember the
            // binding in case the same app polls for it.
            pairings[code] = (pairings[code]?.secret ?? "", FAPairingStatus(status: .bound, deviceToken: "mock-device-\(device.deviceId)",
                                                                             familyId: familyId, familyName: s.family.name))
            return device
        }
    }

    func unbindDevice(_ familyId: String, deviceId: String) async throws {
        await pause()
        try sync {
            try requireHead(familyId)
            families[familyId]?.devices.removeAll { $0.deviceId == deviceId }
        }
    }

    func startPairing(deviceName: String) async throws -> FAPairing {
        await pause()
        return sync {
            let code = String(format: "%06d", Int.random(in: 0..<1_000_000))
            let secret = UUID().uuidString
            pairings[code] = (secret, nil)
            return FAPairing(pairingCode: code, pollSecret: secret, qrPayload: "easyfamily://bind-device?code=\(code)",
                             expiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(300)))
        }
    }

    func pollPairing(code: String, pollSecret: String) async throws -> FAPairingStatus {
        await pause(600)
        return sync {
            guard let p = pairings[code] else { return FAPairingStatus(status: .expired, deviceToken: nil, familyId: nil, familyName: nil) }
            if let b = p.binding { pairings[code] = nil; return b }
            return FAPairingStatus(status: .waiting, deviceToken: nil, familyId: nil, familyName: nil)
        }
    }

    /// Mock only: bind this iPad straight to the demo family, for Simulator runs.
    func demoPairingStatus() -> FAPairingStatus {
        sync { FAPairingStatus(status: .bound, deviceToken: "mock-device", familyId: "Fmine", familyName: families["Fmine"]?.family.name) }
    }

    func deviceMe() async throws -> FADeviceMe {
        await pause()
        return try sync {
            let s = try state("Fmine")
            return FADeviceMe(deviceId: "Dipad", deviceName: "客厅 iPad", familyId: s.family.familyId, familyName: s.family.name,
                              members: s.members.filter { $0.status == .active }.map { FADeviceMember(memberId: $0.memberId, displayName: $0.displayName, ageBand: $0.ageBand) },
                              dataEnabled: true)
        }
    }

    // MARK: - 8. Family data on the shared device (sample figures; any PIN but 000000 unlocks)

    func setDevicePin(_ familyId: String, deviceId: String, pin: String) async throws {
        try await setData(familyId, deviceId, enabled: true)
    }

    func removeDevicePin(_ familyId: String, deviceId: String) async throws {
        try await setData(familyId, deviceId, enabled: false)
    }

    private func setData(_ familyId: String, _ deviceId: String, enabled: Bool) async throws {
        await pause()
        try sync {
            try requireHead(familyId)
            guard let i = families[familyId]?.devices.firstIndex(where: { $0.deviceId == deviceId }) else { return }
            families[familyId]?.devices[i].dataEnabled = enabled
        }
    }

    func unlockDevice(pin: String) async throws -> FADeviceUnlock {
        await pause()
        if pin == "000000" { throw FAError.code("DEVICE_PIN_WRONG", "密码不对，再试一次") }
        return FADeviceUnlock(unlockToken: "mock-unlock", expiresAt: FACalendar.formatLocal(FACalendar.now().addingTimeInterval(900)))
    }

    func lockDevice() async throws {}

    func deviceFinance(month: String, unlockToken: String) async throws -> FADeviceFinance {
        await pause()
        let assets = [AssetItem(id: 1, name: "定期存款", assetType: "savings", value: 200_000, note: nil, createdAt: ""),
                      AssetItem(id: 2, name: "指数基金", assetType: "fund", value: 86_500, note: "每月定投", createdAt: "")]
        let debts = [LiabilityItem(id: 1, name: "车贷", liabilityType: "car_loan", balance: 48_000, monthlyPayment: 2_000,
                                   interestRate: nil, note: nil, createdAt: "")]
        return FADeviceFinance(
            month: month,
            report: FinancialHealthReport(monthlyIncome: 25_000, monthlyExpense: 9_800, netSavings: 15_200, savingsRate: 0.608,
                                          totalAssets: 286_500, liquidAssets: 286_500, assetBreakdown: assets,
                                          totalLiabilities: 48_000, totalMonthlyPayment: 2_000, debtToIncomeRatio: 0.08,
                                          liabilityBreakdown: debts, netWorth: 238_500, emergencyFundMonths: 29,
                                          healthScore: 100, healthLevel: "优秀", suggestions: []),
            familyStats: FamilyBillStats(members: [
                MemberStats(memberId: "self", memberName: "Mike", relation: "本人", income: 25_000, expense: 9_800, netSavings: 15_200),
                MemberStats(memberId: "FMwife", memberName: "妈妈", relation: "配偶", income: 18_000, expense: 6_200, netSavings: 11_800),
            ], totalIncome: 43_000, totalExpense: 16_000, netSavings: 27_000, savingsRate: 0.628))
    }

    func deviceBills(month: String, unlockToken: String) async throws -> [BillItemDto] {
        await pause()
        return [BillItemDto(id: 1, direction: "expense", category: "餐饮", amount: 168.5, note: "周末聚餐", billedAt: "\(month)-06", createdAt: nil),
                BillItemDto(id: 2, direction: "income", category: "工资", amount: 25_000, note: nil, billedAt: "\(month)-05", createdAt: nil)]
    }

    func deviceVehicles(unlockToken: String) async throws -> [VehicleItemDto] {
        await pause()
        return [VehicleItemDto(id: 1, plateNumber: "沪A12345", brand: "大众", model: "途观", year: 2021)]
    }

    func deviceVehicleRecords(_ vehicleId: Int64, unlockToken: String) async throws -> [MaintenanceRecordDto] {
        await pause()
        return [MaintenanceRecordDto(id: 1, vehicleId: vehicleId, serviceDate: "2026-10-18", mileageKm: 42_000, shopName: "4S 店", totalCost: 860,
                                     notes: nil, items: [MaintenanceItemDto(id: 1, category: "保养", itemName: "机油机滤", cost: 860, isDiy: false, notes: nil)])]
    }
}
