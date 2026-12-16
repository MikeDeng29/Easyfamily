import Foundation
import SwiftUI

/// State of the family menu page (board 1, 13, 14): this week / next week, the selected day,
/// generation, likes, headcount top-ups and the offline fallback.
@MainActor
final class FamilyMenuViewModel: ObservableObject {
    @Published var week = 0 { didSet { if week != oldValue { Task { await load() } } } }
    @Published private(set) var menu: FAWeekMenu?
    @Published var selectedDay = FACalendar.today
    @Published private(set) var loading = false
    @Published private(set) var generating = false
    @Published private(set) var generateFailed = false
    @Published private(set) var error: String?
    /// Set when showing the cached menu because the network is down.
    @Published private(set) var offlineSince: Date?
    @Published var toast: FAToastState?

    private let service: FAService
    private(set) var familyId: String?

    init(service: FAService, familyId: String?) {
        self.service = service
        self.familyId = familyId
    }

    var weekOf: String { FACalendar.weekOf(offset: week) }
    var readOnly: Bool { offlineSince != nil }
    var isPending: Bool { menu?.status == .notGenerated }
    private var cacheScope: String { familyId ?? "default" }

    func setFamily(_ id: String?) {
        guard id != familyId else { return }
        familyId = id
        menu = nil
        Task { await load() }
    }

    func load() async {
        let requestedWeek = weekOf
        loading = menu == nil || menu?.weekOf != requestedWeek
        error = nil
        defer { loading = false }
        do {
            let m = try await service.weekMenu(familyId: familyId, weekOf: requestedWeek)
            guard requestedWeek == weekOf else { return }
            apply(m)
            offlineSince = nil
            generateFailed = m.status == .failed
            FAMenuCache.save(m, scope: cacheScope)
        } catch {
            guard requestedWeek == weekOf else { return }
            if error.faIsOffline, let cached = FAMenuCache.load(scope: cacheScope, weekOf: requestedWeek) {
                apply(cached.menu)
                offlineSince = cached.savedAt
            } else {
                self.error = error.faMessage
            }
        }
    }

    private func apply(_ m: FAWeekMenu) {
        menu = m
        let days = FACalendar.days(ofWeek: m.weekOf)
        if !days.contains(selectedDay) {
            selectedDay = days.contains(FACalendar.today) ? FACalendar.today : (days.first ?? FACalendar.today)
        }
    }

    var weekOptions: [FASegmented<Int>.Option] {
        let nextPending = week == 1 ? isPending : false
        return [
            .init(value: 0, title: "本周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 0))),
            .init(value: 1, title: nextPending ? "下周 · 待生成" : "下周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 1))),
        ]
    }

    // MARK: - Actions

    func generate() async {
        generating = true
        generateFailed = false
        defer { generating = false }
        do {
            let m = try await service.generateWeek(familyId: familyId, weekOf: weekOf)
            apply(m)
            FAMenuCache.save(m, scope: cacheScope)
            selectedDay = FACalendar.days(ofWeek: m.weekOf).first ?? selectedDay
        } catch {
            if error.faCode == "MENU_GENERATING" {
                toast = FAToastState(text: "家人正在排这周的菜单，稍后自动刷新")
                try? await Task.sleep(nanoseconds: 4_000_000_000)
                await load()
            } else {
                generateFailed = true
                await load()
                generateFailed = true
            }
        }
    }

    func toggleLike(_ item: FAMenuItem) async {
        guard !readOnly else { return toast = FAToastState(text: "离线时不能点喜欢，联网后再用") }
        let liked = !item.likedByMe
        update(item.itemId) { $0.likedByMe = liked; $0.likeCount += liked ? 1 : -1 }
        do {
            let fresh = try await service.setLike(item.itemId, liked: liked, actingMemberId: nil)
            update(item.itemId) { $0 = fresh }
        } catch {
            update(item.itemId) { $0 = item }
            toast = FAToastState(text: error.faMessage)
        }
    }

    func topUp(date: String, meal: MealKind) async {
        do {
            let r = try await service.adjustMeal(familyId: familyId, date: date, meal: meal)
            await load()
            if r.addedItems.isEmpty {
                toast = FAToastState(text: "这餐的菜已经够了")
            } else {
                toast = FAToastState(text: "已按 \(r.headcount) 人加了 \(r.addedItems.count) 道", actionTitle: r.adjustmentId == nil ? nil : "撤销") { [weak self] in
                    guard let self, let id = r.adjustmentId else { return }
                    Task { await self.undoAdjustment(id) }
                }
            }
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    func undoAdjustment(_ adjustmentId: String) async {
        do {
            try await service.undoAdjustment(adjustmentId)
            await load()
            toast = FAToastState(text: "已撤销调整，原来的菜都保留")
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    func itemsAdded(_ ids: [String], in meal: FAMenuMeal) -> [FAMenuItem] {
        meal.items.filter { ids.contains($0.itemId) }
    }

    private func update(_ itemId: String, _ change: (inout FAMenuItem) -> Void) {
        guard var m = menu else { return }
        for di in m.days.indices {
            for mi in m.days[di].meals.indices {
                if let xi = m.days[di].meals[mi].items.firstIndex(where: { $0.itemId == itemId }) {
                    change(&m.days[di].meals[mi].items[xi])
                    menu = m
                    return
                }
            }
        }
    }
}
