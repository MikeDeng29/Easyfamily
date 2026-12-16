import Foundation

/// Date helpers for the menu. Every menu date is a yyyy-MM-dd string in China time,
/// whatever time zone the phone is in.
@MainActor
enum FACalendar {
    static let timeZone = TimeZone(identifier: "Asia/Shanghai") ?? .current

    static var calendar: Calendar = {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        cal.firstWeekday = 2
        cal.locale = Locale(identifier: "zh_CN")
        return cal
    }()

    private static let dayFormatter: DateFormatter = {
        let f = DateFormatter()
        f.calendar = calendar
        f.timeZone = timeZone
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f
    }()

    /// Injected "now" so previews and UI tests can pin the date.
    static var now: () -> Date = { Date() }

    private static let localFormatter: DateFormatter = {
        let f = DateFormatter()
        f.calendar = calendar
        f.timeZone = timeZone
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        return f
    }()

    static func string(_ date: Date) -> String { dayFormatter.string(from: date) }

    /// "2026-12-06T15:00:00" (China time, no zone) ⇄ Date.
    static func parseLocal(_ s: String?) -> Date? {
        guard let s else { return nil }
        return localFormatter.date(from: String(s.prefix(19)))
    }
    static func formatLocal(_ date: Date) -> String { localFormatter.string(from: date) }
    static func date(_ string: String) -> Date? { dayFormatter.date(from: string) }

    static var today: String { string(now()) }

    static func monday(of date: Date) -> Date {
        let start = calendar.startOfDay(for: date)
        let weekday = calendar.component(.weekday, from: start) // 1 = Sunday
        let back = (weekday + 5) % 7
        return calendar.date(byAdding: .day, value: -back, to: start) ?? start
    }

    /// Monday of this week (offset 0) or next week (offset 1).
    static func weekOf(offset: Int) -> String {
        let monday = monday(of: now())
        return string(calendar.date(byAdding: .day, value: 7 * offset, to: monday) ?? monday)
    }

    static func days(ofWeek weekOf: String) -> [String] {
        guard let monday = date(weekOf) else { return [] }
        return (0..<7).compactMap { calendar.date(byAdding: .day, value: $0, to: monday) }.map(string)
    }

    /// Every day from `from` through `to`, inclusive (at most 62 days).
    static func days(from: String, to: String) -> [String] {
        var result: [String] = []
        var d = from
        while d <= to && result.count < 62 {
            result.append(d)
            d = addDays(1, to: d)
        }
        return result
    }

    static func addDays(_ n: Int, to day: String) -> String {
        guard let d = date(day), let r = calendar.date(byAdding: .day, value: n, to: d) else { return day }
        return string(r)
    }

    /// Sunday 15:00 before the given week: when the automatic generation runs.
    static func generationTime(forWeek weekOf: String) -> Date? {
        guard let monday = date(weekOf),
              let sunday = calendar.date(byAdding: .day, value: -1, to: monday) else { return nil }
        return calendar.date(bySettingHour: 15, minute: 0, second: 0, of: sunday)
    }

    static func isWeekend(_ day: String) -> Bool {
        guard let d = date(day) else { return false }
        let wd = calendar.component(.weekday, from: d)
        return wd == 1 || wd == 7
    }

    /// "周一" … "周日"; "今天" for today when `relative`.
    static func weekdayLabel(_ day: String, relative: Bool = true) -> String {
        if relative && day == today { return "今天" }
        guard let d = date(day) else { return "" }
        let names = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"]
        return names[calendar.component(.weekday, from: d) - 1]
    }

    /// "12/4"
    static func monthDay(_ day: String) -> String {
        guard let d = date(day) else { return day }
        return "\(calendar.component(.month, from: d))/\(calendar.component(.day, from: d))"
    }

    /// "4" (day of month)
    static func dayOfMonth(_ day: String) -> String {
        guard let d = date(day) else { return day }
        return String(calendar.component(.day, from: d))
    }

    /// "11/30 – 12/6"
    static func rangeLabel(weekOf: String) -> String {
        let days = days(ofWeek: weekOf)
        guard let first = days.first, let last = days.last else { return "" }
        return "\(monthDay(first)) – \(monthDay(last))"
    }

    static func isPast(_ day: String) -> Bool { day < today }

    /// Meal cutoffs from the contract: breakfast 10:00, lunch 14:00, dinner 20:00.
    static func isPast(day: String, meal: MealKind) -> Bool {
        if day < today { return true }
        if day > today { return false }
        let hour = calendar.component(.hour, from: now())
        switch meal {
        case .breakfast: return hour >= 10
        case .lunch: return hour >= 14
        case .dinner: return hour >= 20
        }
    }

    /// "周日 12/6 15:00"
    static func generationLabel(_ date: Date) -> String {
        let day = string(date)
        let hour = calendar.component(.hour, from: date)
        return "\(weekdayLabel(day, relative: false)) \(monthDay(day)) \(hour):00"
    }

    /// "12 月 4 日 · 星期五"
    static func longToday() -> String {
        let f = DateFormatter()
        f.calendar = calendar
        f.timeZone = timeZone
        f.locale = Locale(identifier: "zh_CN")
        f.dateFormat = "M 月 d 日 · EEEE"
        return f.string(from: now())
    }

    /// "12/4 09:30"
    static func shortTimestamp(_ date: Date) -> String {
        let f = DateFormatter()
        f.calendar = calendar
        f.timeZone = timeZone
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "M/d HH:mm"
        return f.string(from: date)
    }
}
