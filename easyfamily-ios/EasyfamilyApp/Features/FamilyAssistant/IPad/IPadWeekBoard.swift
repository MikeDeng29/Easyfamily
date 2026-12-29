import SwiftUI

/// The whole week, sized to fill the space it gets. Landscape: one column per day and one row
/// per meal. Portrait: one row per day and one column per meal. Today gets more room, past days
/// step back. Dish names use the largest size at which every meal fits, so nothing is cut off.
struct IPadWeekBoard: View {
    let menu: FAWeekMenu
    let today: String
    let open: (String, MealKind) -> Void
    /// -1 = previous week, 1 = next week.
    let swipe: (Int) -> Void

    private static let gap: CGFloat = 8
    private static let columnLabelWidth: CGFloat = 36
    private static let columnHeaderHeight: CGFloat = 46
    private static let rowLabelWidth: CGFloat = 68
    private static let rowHeaderHeight: CGFloat = 26

    var body: some View {
        GeometryReader { geo in
            let landscape = geo.size.width > geo.size.height && geo.size.width >= 700
            // Small windows (Split View, Slide Over) scroll instead of squeezing the text.
            let height = max(geo.size.height, landscape ? 420 : 780)
            let size = CGSize(width: geo.size.width, height: height)
            if height > geo.size.height {
                ScrollView { board(size, landscape: landscape) }
            } else {
                board(size, landscape: landscape)
                    .highPriorityGesture(DragGesture(minimumDistance: 30).onEnded { g in
                        guard abs(g.translation.width) > 80, abs(g.translation.width) > 2 * abs(g.translation.height) else { return }
                        swipe(g.translation.width < 0 ? 1 : -1)
                    })
            }
        }
    }

    @ViewBuilder
    private func board(_ size: CGSize, landscape: Bool) -> some View {
        if landscape { columns(size) } else { rows(size) }
    }

    // MARK: - Landscape

    private func columns(_ size: CGSize) -> some View {
        let widths = split(size.width - Self.columnLabelWidth - Self.gap * 7, by: menu.days.map(dayWeight))
        let heights = split(size.height - Self.columnHeaderHeight, by: MealKind.allCases.map(mealWeight))
        let fonts = fontSizes { day, meal in CGSize(width: widths[day], height: heights[meal]) }
        return HStack(alignment: .top, spacing: Self.gap) {
            VStack(spacing: 0) {
                Color.clear.frame(height: Self.columnHeaderHeight)
                ForEach(MealKind.allCases) { meal in
                    VStack(spacing: 2) { ForEach(Array(meal.label), id: \.self) { Text(String($0)) } }
                        .font(.system(size: 17, weight: .bold))
                        .foregroundColor(FAColor.mealBadge(meal).fg)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(meal.label)
                        .frame(width: Self.columnLabelWidth, height: heights[meal.index])
                }
            }
            ForEach(Array(menu.days.enumerated()), id: \.element.id) { i, day in
                VStack(spacing: 0) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(weekday(day.date)).font(.system(size: 18, weight: .bold))
                        Text(FACalendar.monthDay(day.date)).font(.system(size: 14)).monospacedDigit()
                    }
                    .lineLimit(1).minimumScaleFactor(0.7)
                    .foregroundColor(headerInk(day.date))
                    .frame(width: widths[i], height: Self.columnHeaderHeight)
                    .background(day.date == today ? FAColor.accent : Color.clear)
                    ForEach(MealKind.allCases) { meal in
                        cell(day, meal, size: CGSize(width: widths[i], height: heights[meal.index]), fonts: fonts)
                            .overlay(alignment: .top) { hairline.frame(height: 1) }
                    }
                }
                .modifier(DayCard(isToday: day.date == today, isPast: day.date < today))
            }
        }
    }

    // MARK: - Portrait

    private func rows(_ size: CGSize) -> some View {
        let width = (size.width - Self.rowLabelWidth) / 3
        let heights = split(size.height - Self.rowHeaderHeight - Self.gap * 7, by: menu.days.map(dayWeight))
        let fonts = fontSizes { day, _ in CGSize(width: width, height: heights[day]) }
        return VStack(spacing: Self.gap) {
            HStack(spacing: 0) {
                Color.clear.frame(width: Self.rowLabelWidth)
                ForEach(MealKind.allCases) { meal in
                    Text(meal.label).font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.mealBadge(meal).fg)
                        .frame(width: width)
                }
            }
            .frame(height: Self.rowHeaderHeight)
            ForEach(Array(menu.days.enumerated()), id: \.element.id) { i, day in
                HStack(spacing: 0) {
                    VStack(spacing: 2) {
                        Text(weekday(day.date)).font(.system(size: 18, weight: .bold))
                        Text(FACalendar.monthDay(day.date)).font(.system(size: 14)).monospacedDigit()
                    }
                    .foregroundColor(headerInk(day.date))
                    .frame(width: Self.rowLabelWidth, height: heights[i])
                    .background(day.date == today ? FAColor.accent : Color.clear)
                    ForEach(MealKind.allCases) { meal in
                        cell(day, meal, size: CGSize(width: width, height: heights[i]), fonts: fonts)
                            .overlay(alignment: .leading) { hairline.frame(width: 1) }
                    }
                }
                .modifier(DayCard(isToday: day.date == today, isPast: day.date < today))
            }
        }
    }

    // MARK: - Pieces

    private var hairline: some View { FAColor.border.opacity(0.7) }

    private func cell(_ day: FAMenuDay, _ kind: MealKind, size: CGSize, fonts: (today: CGFloat, other: CGFloat)) -> some View {
        let isToday = day.date == today
        return Button { open(day.date, kind) } label: {
            IPadBoardCell(meal: day.meal(kind), size: size, font: isToday ? fonts.today : fonts.other,
                          isNext: isToday && kind == nextMeal, isPast: FACalendar.isPast(day: day.date, meal: kind))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(spoken(day, kind))
        .accessibilityHint("打开这一餐，可以点喜欢、看做法、加菜")
        .accessibilityIdentifier("cell-\(day.date)-\(kind.rawValue)")
    }

    /// The meal coming up today, picked out on the board.
    private var nextMeal: MealKind? { MealKind.allCases.first { !FACalendar.isPast(day: today, meal: $0) } }

    private func spoken(_ day: FAMenuDay, _ kind: MealKind) -> String {
        let meal = day.meal(kind)
        let dishes = (meal?.items ?? []).map(\.dishName).joined(separator: "、")
        let people = meal.map { $0.headcount == 0 ? "，不在家吃" : "，\($0.headcount) 人吃" } ?? ""
        return "\(weekday(day.date))\(kind.label)\(people)\(dishes.isEmpty ? "，还没有菜" : "，\(dishes)")"
    }

    private func weekday(_ date: String) -> String {
        date == today ? "今天" : FACalendar.weekdayLabel(date, relative: false)
    }

    private func headerInk(_ date: String) -> Color {
        date == today ? .white : date < today ? FAColor.ink3 : FAColor.ink
    }

    // MARK: - Sizes

    private func dayWeight(_ day: FAMenuDay) -> CGFloat {
        guard menu.days.contains(where: { $0.date == today }) else { return 1 }
        return day.date == today ? 1.4 : day.date < today ? 0.85 : 1
    }

    /// Rows are as tall as their fullest meal needs, so a two-dish breakfast leaves room for dinner.
    private func mealWeight(_ kind: MealKind) -> CGFloat {
        CGFloat(max(2, menu.days.map { $0.meal(kind)?.items.count ?? 0 }.max() ?? 2)) + 1.2
    }

    private func split(_ total: CGFloat, by weights: [CGFloat]) -> [CGFloat] {
        let sum = weights.reduce(0, +)
        return weights.map { max(0, total) * $0 / max(sum, 1) }
    }

    /// One size for today and one for the other days, so the board reads evenly.
    private func fontSizes(_ cellSize: (Int, Int) -> CGSize) -> (today: CGFloat, other: CGFloat) {
        var todaySize = IPadBoardCell.largestToday
        var otherSize = IPadBoardCell.largest
        for (i, day) in menu.days.enumerated() {
            for kind in MealKind.allCases {
                let fit = IPadBoardCell.fittingFont(day.meal(kind)?.items ?? [], in: cellSize(i, kind.index),
                                                    max: day.date == today ? IPadBoardCell.largestToday : IPadBoardCell.largest)
                if day.date == today { todaySize = min(todaySize, fit) } else { otherSize = min(otherSize, fit) }
            }
        }
        return (max(todaySize, otherSize), otherSize)
    }
}

/// One day on the board.
private struct DayCard: ViewModifier {
    let isToday: Bool
    let isPast: Bool

    func body(content: Content) -> some View {
        content
            .background(isPast ? FAColor.divider : Color.white)
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(isToday ? FAColor.accent : isPast ? .clear : FAColor.border, lineWidth: isToday ? 2 : 1))
    }
}

/// One meal on the board: how many people eat, then the dishes. A heart marks a dish someone likes;
/// how many is in the meal panel, which leaves room for larger names here.
struct IPadBoardCell: View {
    let meal: FAMenuMeal?
    let size: CGSize
    let font: CGFloat
    let isNext: Bool
    let isPast: Bool

    static let largest: CGFloat = 21
    static let largestToday: CGFloat = 25
    static let smallest: CGFloat = 13
    /// Above this size a dish (with its likes) must fit on one line; below it, long names may wrap.
    private static let wrapBelow: CGFloat = 14
    private static let padding: CGFloat = 8
    private static let captionHeight: CGFloat = 20

    var body: some View {
        let items = meal?.items ?? []
        let columns = Self.columns(items, in: size, font: font)
        let shown = Self.visibleCount(items, in: size, font: font, columns: columns)
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 6) {
                Text(caption)
                if isNext { Text("下一餐").fontWeight(.bold).foregroundColor(FAColor.accent) }
                Spacer(minLength: 0)
            }
            .font(.system(size: 13)).foregroundColor(FAColor.ink3).lineLimit(1)
            .frame(height: Self.captionHeight, alignment: .top)
            HStack(alignment: .top, spacing: 8) {
                ForEach(0..<columns, id: \.self) { c in
                    VStack(alignment: .leading, spacing: Self.spacing(font)) {
                        ForEach(Array(items.prefix(shown).enumerated()).filter { $0.offset % columns == c }, id: \.element.id) { _, item in
                            dish(item)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if shown < items.count {
                Text("还有 \(items.count - shown) 道").font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.accent).padding(.top, 4)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Self.padding)
        .padding(.top, 8)
        .frame(width: size.width, height: size.height, alignment: .topLeading)
        .background(isNext ? FAColor.accentSoft : Color.clear)
        .contentShape(Rectangle())
        .clipped()
    }

    private var caption: String {
        guard let meal else { return "" }
        return meal.headcount == 0 ? "不在家吃" : "\(meal.headcount) 人"
    }

    private func dish(_ item: FAMenuItem) -> some View {
        var text = Text(item.dishName).font(.system(size: font, weight: isNext ? .semibold : .regular))
            .foregroundColor(isPast ? FAColor.ink3 : FAColor.ink)
        if let who = item.addedBy?.displayName, item.isManual {
            text = text + Text(" \(who)加").font(.system(size: font * 0.65, weight: .semibold)).foregroundColor(FAColor.green)
        }
        if item.likeCount > 0 {
            text = text + Text(" ♥").font(.system(size: font * 0.65, weight: .semibold)).foregroundColor(FAColor.accent)
        }
        return text.fixedSize(horizontal: false, vertical: true)
    }

    // MARK: - Fitting

    /// Width of a dish in em: Chinese characters are 1 em, Latin letters and digits about 0.6.
    private static func ems(_ item: FAMenuItem) -> CGFloat {
        func width(_ s: String) -> CGFloat { s.reduce(0) { $0 + ($1.isASCII ? 0.6 : 1) } }
        var w = width(item.dishName)
        if item.isManual, let who = item.addedBy?.displayName { w += 0.65 * (width(who) + 1.6) }
        if item.likeCount > 0 { w += 0.65 * 1.4 }
        return w
    }

    private static func spacing(_ font: CGFloat) -> CGFloat { font * 0.3 }

    private static func columnWidth(_ width: CGFloat, _ columns: Int) -> CGFloat {
        (width - 2 * padding - 8 * CGFloat(columns - 1)) / CGFloat(columns)
    }

    /// Fits in height, and at readable sizes without breaking a dish over two lines.
    private static func fits(_ items: [FAMenuItem], font: CGFloat, in size: CGSize, columns: Int) -> Bool {
        if font > wrapBelow, items.contains(where: { ems($0) * font * 1.03 > columnWidth(size.width, columns) }) { return false }
        return height(items, font: font, width: size.width, columns: columns) <= room(size)
    }

    private static func height(_ items: [FAMenuItem], font: CGFloat, width: CGFloat, columns: Int) -> CGFloat {
        let perLine = max(1, columnWidth(width, columns) / (font * 1.03))
        return (0..<columns).map { c in
            items.enumerated().filter { $0.offset % columns == c }
                .reduce(CGFloat(0)) { $0 + (ems($1.element) / perLine).rounded(.up) * font * 1.4 + spacing(font) }
        }.max() ?? 0
    }

    private static func room(_ size: CGSize) -> CGFloat { size.height - captionHeight - 12 }

    static func fittingFont(_ items: [FAMenuItem], in size: CGSize, max largest: CGFloat) -> CGFloat {
        var font = largest
        while font > smallest {
            let options = size.width >= 180 ? [1, 2] : [1]
            if options.contains(where: { fits(items, font: font, in: size, columns: $0) }) { return font }
            font -= 1
        }
        return smallest
    }

    /// Two columns only when one doesn't fit and the cell is wide enough.
    private static func columns(_ items: [FAMenuItem], in size: CGSize, font: CGFloat) -> Int {
        guard size.width >= 180, items.count > 1 else { return 1 }
        return fits(items, font: font, in: size, columns: 1) ? 1 : 2
    }

    private static func visibleCount(_ items: [FAMenuItem], in size: CGSize, font: CGFloat, columns: Int) -> Int {
        if height(items, font: font, width: size.width, columns: columns) <= room(size) { return items.count }
        var n = items.count
        while n > 0, height(Array(items.prefix(n)), font: font, width: size.width, columns: columns) > room(size) - 22 { n -= 1 }
        return n
    }
}
