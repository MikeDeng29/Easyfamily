import SwiftUI

/// 加一道菜 (board 4). Past days are allowed (to record what was eaten). Before generation the
/// dish counts toward the meal's dish count; after, it is one more dish next to the auto ones.
struct AddDishView: View {
    let service: FAService
    let familyId: String?
    /// iPad: the member picked in "我是谁".
    let actingMemberId: String?
    var title = "加一道菜"
    var showTempChangeLink = true
    var onAdded: (FAMenuItem) -> Void = { _ in }

    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var week: Int
    @State private var date: String
    @State private var meal: MealKind
    @State private var menu: FAWeekMenu?
    @State private var saving = false
    @State private var error: String?
    @FocusState private var nameFocused: Bool

    init(service: FAService, familyId: String?, initialWeek: Int, initialDate: String, initialMeal: MealKind,
         actingMemberId: String?, title: String = "加一道菜", showTempChangeLink: Bool = true,
         onAdded: @escaping (FAMenuItem) -> Void = { _ in }) {
        self.service = service
        self.familyId = familyId
        self.actingMemberId = actingMemberId
        self.title = title
        self.showTempChangeLink = showTempChangeLink
        self.onAdded = onAdded
        _week = State(initialValue: initialWeek)
        _date = State(initialValue: initialDate)
        _meal = State(initialValue: initialMeal)
    }

    private var trimmed: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var canSave: Bool { !trimmed.isEmpty && trimmed.count <= 30 && !saving }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("想吃什么").font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.ink2)
                        TextField("比如：清蒸大闸蟹", text: $name)
                            .font(.system(size: 17))
                            .focused($nameFocused)
                            .submitLabel(.done)
                            .padding(.horizontal, 14)
                            .frame(minHeight: 50)
                            .background(Color.white)
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(nameFocused ? FAColor.accent : FAColor.border, lineWidth: 1.5))
                            .clipShape(RoundedRectangle(cornerRadius: 14))
                        if trimmed.count > 30 {
                            Text("菜名最多 30 个字").font(.system(size: 12)).foregroundColor(AppPalette.error)
                        }
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            FASectionTitle(text: "加到哪天")
                            Picker("周", selection: $week) {
                                Text("本周").tag(0)
                                Text("下周").tag(1)
                            }
                            .pickerStyle(.segmented)
                            .frame(width: 140)
                        }
                        FADayStrip(days: FACalendar.days(ofWeek: FACalendar.weekOf(offset: week)), selected: $date)
                        Text("过去的日子也能加，用来记下那天吃了什么。").font(.system(size: 12)).foregroundColor(FAColor.ink3)
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        FASectionTitle(text: "哪一餐")
                        FASegmented(options: MealKind.allCases.map { FASegmented<MealKind>.Option(value: $0, title: $0.label) }, selection: $meal)
                    }

                    contextCard

                    if let error {
                        Text(error).font(.system(size: 13)).foregroundColor(AppPalette.error)
                    }
                }
                .padding(20)
            }
            .background(FAColor.background)
            .safeAreaInset(edge: .bottom) {
                Button(saving ? "正在加…" : "加到菜单") { Task { await save() } }
                    .buttonStyle(FAPrimaryButtonStyle(enabled: canSave))
                    .disabled(!canSave)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 10)
                    .background(FAColor.background)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
            }
            .task(id: week) {
                let days = FACalendar.days(ofWeek: FACalendar.weekOf(offset: week))
                if !days.contains(date) { date = days.first(where: { !FACalendar.isPast($0) }) ?? days.first ?? date }
                menu = try? await service.weekMenu(familyId: familyId, weekOf: FACalendar.weekOf(offset: week))
            }
            .onAppear { nameFocused = true }
        }
    }

    @ViewBuilder
    private var contextCard: some View {
        let plan = menu?.day(date)?.meal(meal)
        let people = plan?.headcount
        VStack(alignment: .leading, spacing: 6) {
            Text("\(week == 1 ? "下" : "")\(FACalendar.weekdayLabel(date)) \(FACalendar.monthDay(date)) \(meal.label)\(people.map { " · \($0) 人吃" } ?? "")")
                .font(.system(size: 15, weight: .bold)).foregroundColor(FAColor.ink)
            if menu?.status == .notGenerated {
                let n = plan?.targetDishCount ?? 0
                Text(n > 1
                     ? "\(week == 1 ? "下周" : "本周")菜单还没生成。这道菜会算进这餐的 \(n) 道里，另外 \(max(0, n - 1 - (plan?.items.count ?? 0))) 道自动配齐。"
                     : "菜单还没生成。这道菜会算进这餐的道数里，其余自动配齐。")
                    .font(.system(size: 13)).foregroundColor(FAColor.ink2)
            } else {
                Text("菜单已经生成：自动推荐的菜都保留，这餐会多一道。")
                    .font(.system(size: 13)).foregroundColor(FAColor.ink2)
            }
            if showTempChangeLink && !FACalendar.isPast(day: date, meal: meal) {
                NavigationLink {
                    TempChangeView(service: service, familyId: familyId, initialDate: date, initialMeal: meal)
                } label: {
                    HStack(spacing: 4) {
                        Text("这餐有客人？去登记人数")
                        Image(systemName: "chevron.right").font(.system(size: 11, weight: .semibold))
                    }
                    .font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.accent)
                    .frame(minHeight: 36)
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(FAColor.accentSoft.opacity(0.6))
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }

    private func save() async {
        saving = true
        error = nil
        defer { saving = false }
        do {
            let item = try await service.addItem(familyId: familyId, date: date, meal: meal, dishName: trimmed, actingMemberId: actingMemberId)
            onAdded(item)
            dismiss()
        } catch {
            self.error = error.faMessage
        }
    }
}
