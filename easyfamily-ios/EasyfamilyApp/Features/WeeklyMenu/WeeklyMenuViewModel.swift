import Foundation

@MainActor
class WeeklyMenuViewModel: ObservableObject {
    @Published var menu: WeeklyMenuResponse?
    @Published var loading = false
    @Published var error: String?
    @Published var actionError: String?
    @Published var likedDishes: Set<String> = []
    /// 0 = this week, 1 = next week (published Sunday afternoon).
    @Published var weekOffset = 0

    private let defaultsKey: String = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-'W'ww"
        f.locale = Locale(identifier: "zh_CN")
        return "likedDishes-\(f.string(from: Date()))"
    }()

    init() {
        // Restore likes for the current ISO week from UserDefaults.
        let stored = UserDefaults.standard.stringArray(forKey: defaultsKey) ?? []
        likedDishes = Set(stored)
    }

    /// yyyy-MM-dd of a date in the selected week, in China time; nil = let the server pick the current week.
    private var selectedWeekOf: String? {
        guard weekOffset != 0 else { return nil }
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(identifier: "Asia/Shanghai") ?? .current
        guard let date = cal.date(byAdding: .day, value: 7 * weekOffset, to: Date()) else { return nil }
        let f = DateFormatter()
        f.calendar = cal
        f.timeZone = cal.timeZone
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f.string(from: date)
    }

    func load(token: String) async {
        loading = true
        error = nil
        defer { loading = false }
        do {
            menu = try await APIService.weeklyMenu(token: token, weekOf: selectedWeekOf)
        } catch {
            self.error = error.localizedDescription
        }
    }

    func refresh(token: String) async {
        await load(token: token)
    }

    func switchWeek(to offset: Int, token: String) async {
        guard offset != weekOffset else { return }
        weekOffset = offset
        menu = nil
        await load(token: token)
    }

    /// Adds a dish to the shared family menu; every family member sees it.
    func addDish(token: String, date: String, mealType: MealType, dishName: String) async -> Bool {
        let name = dishName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return false }
        do {
            _ = try await APIService.addMenuItem(token: token, date: date, mealType: mealType, dishName: name)
            await reloadQuietly(token: token)
            return true
        } catch {
            actionError = error.localizedDescription
            return false
        }
    }

    func deleteDish(token: String, item: MenuItemDto) async {
        guard item.isManual else { return }
        do {
            try await APIService.deleteMenuItem(token: token, itemId: item.itemId)
            await reloadQuietly(token: token)
        } catch {
            actionError = error.localizedDescription
        }
    }

    private func reloadQuietly(token: String) async {
        if let updated = try? await APIService.weeklyMenu(token: token, weekOf: selectedWeekOf) {
            menu = updated
        }
    }

    func toggleLike(token: String, dishName: String) {
        guard !likedDishes.contains(dishName) else { return }
        likedDishes.insert(dishName)
        UserDefaults.standard.set(Array(likedDishes), forKey: defaultsKey)
        Task {
            try? await APIService.markDishPreference(token: token, dishName: dishName)
        }
    }
}
