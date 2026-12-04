import SwiftUI

/// 添加临时变化 (board 12): guests, someone away, someone extra at home, for a range of days and
/// meals. The preview says what happens to each meal; on save, generated meals that now have
/// more people than dishes are topped up (existing dishes always stay).
struct TempChangeView: View {
    let service: FAService
    let familyId: String?
    var onSaved: () -> Void = {}

    @Environment(\.dismiss) private var dismiss
    @State private var type: MealChangeType = .guests
    @State private var guests = 2
    @State private var memberId: String?
    @State private var members: [FAMember] = []
    @State private var start: String
    @State private var end: String?
    @State private var meals: Set<MealKind>
    @State private var note = ""
    @State private var existing: [FAMealChange] = []
    @State private var menus: [String: FAWeekMenu] = [:]
    @State private var saving = false
    @State private var error: String?

    private let days: [String] = (0..<10).map { FACalendar.addDays($0, to: FACalendar.today) }

    init(service: FAService, familyId: String?, initialDate: String, initialMeal: MealKind, onSaved: @escaping () -> Void = {}) {
        self.service = service
        self.familyId = familyId
        self.onSaved = onSaved
        _start = State(initialValue: max(initialDate, FACalendar.today))
        _meals = State(initialValue: [initialMeal])
    }

    private var lo: String { start }
    private var hi: String { end ?? start }
    private var selectedDays: [String] { FACalendar.days(from: lo, to: hi) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                typePicker
                if type == .guests { guestStepper } else { memberPicker }
                daysSection
                mealsSection
                TextField("备注（可不填，比如：出差）", text: $note)
                    .font(.system(size: 15))
                    .padding(.horizontal, 14).frame(minHeight: 46)
                    .background(Color.white)
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(FAColor.border, lineWidth: 1.5))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                if let overlap = overlapText { FANote(text: overlap, bg: FAColor.amberSoft) }
                previewCard
                if let error { Text(error).font(.system(size: 13)).foregroundColor(AppPalette.error) }
            }
            .padding(20)
        }
        .background(FAColor.background)
        .safeAreaInset(edge: .bottom) {
            Button(saving ? "正在保存…" : "保存") { Task { await save() } }
                .buttonStyle(FAPrimaryButtonStyle(enabled: canSave))
                .disabled(!canSave)
                .padding(.horizontal, 20).padding(.vertical, 10)
                .background(FAColor.background)
        }
        .navigationTitle("添加临时变化")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
        }
        .task { await load() }
    }

    private var canSave: Bool {
        !saving && !validMeals.isEmpty && (type == .guests || memberId != nil)
    }

    /// Meals in the range that haven't passed yet.
    private var validMeals: [(String, MealKind)] {
        selectedDays.flatMap { d in MealKind.allCases.filter { meals.contains($0) && !FACalendar.isPast(day: d, meal: $0) }.map { (d, $0) } }
    }

    private func load() async {
        let fid = familyId ?? ""
        if let detail = try? await service.familyDetail(fid.isEmpty ? "current" : fid) {
            members = detail.members.filter { $0.status == .active }
            if memberId == nil { memberId = members.first(where: \.isMe)?.memberId }
        }
        existing = (try? await service.mealChanges(fid, from: days.first!, to: days.last!)) ?? []
        for w in Set(days.map { FACalendar.string(FACalendar.monday(of: FACalendar.date($0)!)) }) {
            if let m = try? await service.weekMenu(familyId: familyId, weekOf: w) { menus[w] = m }
        }
    }

    // MARK: - Pickers

    private var typePicker: some View {
        HStack(spacing: 8) {
            ForEach(MealChangeType.allCases) { t in
                let on = t == type
                Button { type = t } label: {
                    Text(t.label).font(.system(size: 14, weight: on ? .bold : .regular))
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .foregroundColor(on ? .white : FAColor.ink)
                        .background(on ? FAColor.accent : Color.white)
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(on ? FAColor.accent : FAColor.border, lineWidth: 1.5))
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? [.isSelected] : [])
            }
        }
    }

    private var guestStepper: some View {
        HStack {
            Text("来几位客人").font(.system(size: 15)).foregroundColor(FAColor.ink)
            Spacer()
            Button { guests = max(1, guests - 1) } label: { Image(systemName: "minus").frame(width: 44, height: 44) }
                .accessibilityLabel("少一位")
            Text("\(guests)").font(.system(size: 20, weight: .bold)).monospacedDigit().frame(minWidth: 32)
                .accessibilityLabel("\(guests) 位客人")
            Button { guests = min(30, guests + 1) } label: { Image(systemName: "plus").frame(width: 44, height: 44) }
                .accessibilityLabel("多一位")
        }
        .foregroundColor(FAColor.accent)
        .faCard(padding: 10)
    }

    private var memberPicker: some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: type == .away ? "谁不在家" : "谁额外在家")
            FAChipGrid(items: members.map(\.displayName),
                       isOn: { name in members.first { $0.displayName == name }?.memberId == memberId },
                       toggle: { name in memberId = members.first { $0.displayName == name }?.memberId },
                       minWidth: 72)
        }
    }

    private var daysSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: "哪几天", trailing: "点两天选一段")
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 5), spacing: 6) {
                ForEach(days, id: \.self) { d in
                    let on = d >= lo && d <= hi
                    Button {
                        if end == nil && d > start { end = d } else { start = d; end = nil }
                    } label: {
                        VStack(spacing: 1) {
                            Text(FACalendar.weekdayLabel(d)).font(.system(size: 11))
                            Text(FACalendar.monthDay(d)).font(.system(size: 14, weight: .bold))
                        }
                        .frame(maxWidth: .infinity, minHeight: 50)
                        .foregroundColor(on ? .white : FAColor.ink)
                        .background(on ? FAColor.accent : Color.white)
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(FACalendar.weekdayLabel(d)) \(FACalendar.monthDay(d))")
                    .accessibilityAddTraits(on ? [.isSelected] : [])
                }
            }
        }
    }

    private var mealsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: "哪几餐", trailing: "可多选；已经过去的餐不能改")
            HStack(spacing: 8) {
                ForEach(MealKind.allCases) { m in
                    let past = selectedDays.allSatisfy { FACalendar.isPast(day: $0, meal: m) }
                    let on = meals.contains(m) && !past
                    Button {
                        if meals.contains(m) { meals.remove(m) } else { meals.insert(m) }
                    } label: {
                        Text(past ? "\(m.label) · 已过" : m.label)
                            .font(.system(size: 14, weight: on ? .bold : .regular))
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .foregroundColor(past ? FAColor.ink3 : on ? FAColor.coralInk : FAColor.ink)
                            .background(past ? FAColor.divider : on ? FAColor.accentSoft : Color.white)
                            .overlay(RoundedRectangle(cornerRadius: 12).stroke(on ? FAColor.accent : FAColor.border, lineWidth: 1.5))
                            .clipShape(RoundedRectangle(cornerRadius: 12))
                    }
                    .buttonStyle(.plain)
                    .disabled(past)
                    .accessibilityAddTraits(on ? [.isSelected] : [])
                }
            }
        }
    }

    // MARK: - Preview

    private var delta: Int {
        switch type {
        case .guests: return guests
        case .away: return -1
        case .home: return 1
        }
    }

    private func plan(_ day: String, _ meal: MealKind) -> (menu: FAWeekMenu?, meal: FAMenuMeal?) {
        let w = FACalendar.string(FACalendar.monday(of: FACalendar.date(day) ?? Date()))
        let m = menus[w]
        return (m, m?.day(day)?.meal(meal))
    }

    private var previewLines: [String] {
        validMeals.map { day, meal in
            let (menu, p) = plan(day, meal)
            let b = p?.headcount ?? 0
            let a = max(0, b + delta)
            let label = "\(FACalendar.weekdayLabel(day)) \(FACalendar.monthDay(day)) \(meal.label)"
            let dishes = { (n: Int) in meal == .breakfast ? 2 : max(2, n) }
            if a == 0 { return "\(label)：这餐不在家吃" }
            if menu?.status != .generated { return "\(label)：生成时按 \(a) 人排\(meal == .breakfast ? " 2 样" : " \(dishes(a)) 道")" }
            let current = p?.items.count ?? 0
            if dishes(a) > current { return "\(label)：\(b) 人 → \(a) 人，加 \(dishes(a) - current) 道（共 \(dishes(a)) 道）" }
            return "\(label)：\(b) 人 → \(a) 人，菜不变，分量按 \(a) 人"
        }
    }

    private var previewCard: some View {
        let lines = previewLines
        return VStack(alignment: .leading, spacing: 6) {
            Text("保存后").font(.system(size: 14, weight: .bold)).foregroundColor(FAColor.ink)
            if lines.isEmpty {
                Text("还没选餐").font(.system(size: 13)).foregroundColor(FAColor.ink3)
            }
            ForEach(Array(lines.prefix(4).enumerated()), id: \.offset) { _, l in
                Text(l).font(.system(size: 13)).foregroundColor(FAColor.ink2)
            }
            if lines.count > 4 { Text("……共 \(lines.count) 餐").font(.system(size: 13)).foregroundColor(FAColor.ink3) }
            Text("已有的菜都保留。过了这几天，这条变化自动消失。").font(.system(size: 12)).foregroundColor(FAColor.ink3)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(FAColor.violetSoft.opacity(0.6))
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }

    private var overlapText: String? {
        let hits = existing.filter { c in validMeals.contains { c.covers(date: $0.0, meal: $0.1) } }
        guard !hits.isEmpty else { return nil }
        let names = hits.prefix(2).map { c in "\(c.title)\(c.createdByName.map { "（\($0)登记）" } ?? "")" }
        return "这几餐已有：\(names.joined(separator: "；"))\(hits.count > 2 ? " 等" : "")。会叠加计算。"
    }

    // MARK: - Save

    private func save() async {
        saving = true
        error = nil
        defer { saving = false }
        let fid = familyId ?? ""
        let request = FAMealChangeRequest(type: type, memberId: type == .guests ? nil : memberId,
                                          guestCount: type == .guests ? guests : nil,
                                          startDate: lo, endDate: hi, meals: MealKind.allCases.filter { meals.contains($0) },
                                          note: note.trimmingCharacters(in: .whitespaces).isEmpty ? nil : String(note.prefix(50)))
        do {
            let result = try await service.createMealChange(fid, request)
            // Generated meals that now have more people than dishes get topped up.
            for a in result.affectedMeals where a.targetDishCount > a.currentDishCount && plan(a.date, a.mealType).menu?.status == .generated {
                _ = try? await service.adjustMeal(familyId: familyId, date: a.date, meal: a.mealType)
            }
            onSaved()
            dismiss()
        } catch {
            self.error = error.faMessage
        }
    }
}
