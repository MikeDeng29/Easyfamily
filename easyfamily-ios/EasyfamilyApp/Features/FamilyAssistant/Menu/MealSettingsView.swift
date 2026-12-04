import SwiftUI

/// 谁在家吃饭 (board 11): each member's weekday / weekend schedule, the resulting headcount and
/// dish count per meal, and the list of temporary changes. Only how many people eat is shown,
/// never where anyone is.
struct MealSettingsView: View {
    let service: FAService
    let familyId: String?

    @EnvironmentObject private var context: FamilyContext
    @State private var dayType: DayType = .weekday
    @State private var rows: [FAScheduleMember] = []
    @State private var members: [FAMember] = []
    @State private var changes: [FAMealChange] = []
    @State private var loading = true
    @State private var showAddChange = false
    @State private var toast: FAToastState?

    private var fid: String { familyId ?? context.current?.familyId ?? "" }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                FASegmented(options: DayType.allCases.map { FASegmented<DayType>.Option(value: $0, title: $0.label) }, selection: $dayType)
                scheduleCard
                FANote(text: "几人吃就做几道（汤算一道），最少 2 道；早餐固定 2 样。改了以后，已经排好的菜不会自动变；人数比菜多时，菜单里会提示“按人数补菜”。")
                changesCard
                FANote(text: "每个人都能改自己的安排；不用 App 的家人由户主代改。只显示几人吃，不显示去了哪。", bg: .clear)
            }
            .padding(20)
        }
        .background(FAColor.background)
        .navigationTitle("谁在家吃饭")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showAddChange, onDismiss: { Task { await load() } }) {
            NavigationStack {
                TempChangeView(service: service, familyId: fid, initialDate: FACalendar.today, initialMeal: .dinner)
            }
        }
        .faToast($toast)
        .task { await load() }
    }

    private func load() async {
        do {
            // Sequential: FAService is main-actor isolated, so `async let` would
            // send it across actors. The calls are quick and the mock is local.
            rows = try await service.schedule(fid)
            members = (try? await service.familyDetail(fid))?.members ?? []
            changes = (try? await service.mealChanges(fid, from: FACalendar.today,
                                                      to: FACalendar.addDays(31, to: FACalendar.today))) ?? []
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
        loading = false
    }

    // MARK: - Schedule grid

    private var scheduleCard: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Spacer().frame(maxWidth: .infinity)
                ForEach(MealKind.allCases) { meal in
                    Text(meal.label).font(.system(size: 12, weight: .semibold)).foregroundColor(FAColor.ink2).frame(width: 56)
                }
            }
            .padding(.bottom, 6)

            if loading { ProgressView().padding() }

            ForEach(rows) { row in
                HStack(spacing: 0) {
                    HStack(spacing: 10) {
                        FAAvatar(text: row.avatar, size: 34)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(row.displayName).font(.system(size: 15, weight: .semibold)).foregroundColor(FAColor.ink)
                            Text(note(for: row)).font(.system(size: 11)).foregroundColor(FAColor.ink3).lineLimit(1)
                        }
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity)
                    ForEach(MealKind.allCases) { meal in
                        cell(row, meal)
                    }
                }
                .padding(.vertical, 6)
                Divider().overlay(FAColor.divider)
            }

            HStack(spacing: 0) {
                Text("几人吃 / 几道").font(.system(size: 12, weight: .semibold)).foregroundColor(FAColor.ink2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                ForEach(MealKind.allCases) { meal in
                    let n = rows.filter { $0.flags(dayType)[meal] }.count
                    VStack(spacing: 1) {
                        Text(n == 0 ? "—" : "\(n) 人").font(.system(size: 14, weight: .bold)).foregroundColor(FAColor.ink)
                        Text(n == 0 ? "不在家吃" : meal == .breakfast ? "2 样" : "\(max(2, n)) 道")
                            .font(.system(size: 11)).foregroundColor(FAColor.ink3)
                    }
                    .frame(width: 56)
                }
            }
            .padding(.top, 8)
        }
        .faCard()
    }

    private func note(for row: FAScheduleMember) -> String {
        guard let m = members.first(where: { $0.memberId == row.memberId }) else { return "" }
        var parts: [String] = []
        if m.isHead { parts.append("户主") }
        if m.isMe { parts.append("我") }
        if !m.hasApp { parts.append("不用 App") }
        if let a = m.ageBand, a != .adult { parts.append(a.label) }
        return parts.joined(separator: " · ")
    }

    private func cell(_ row: FAScheduleMember, _ meal: MealKind) -> some View {
        let home = row.flags(dayType)[meal]
        return Button {
            Task { await toggle(row, meal) }
        } label: {
            Image(systemName: home ? "house.fill" : "minus")
                .font(.system(size: home ? 16 : 14, weight: .semibold))
                .foregroundColor(home ? FAColor.accent : FAColor.ink3.opacity(0.6))
                .frame(width: 44, height: 40)
                .background(home ? FAColor.accentSoft : FAColor.divider)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .frame(width: 56)
        }
        .buttonStyle(.plain)
        .disabled(!row.canEdit)
        .opacity(row.canEdit ? 1 : 0.6)
        .accessibilityLabel("\(row.displayName)\(dayType.label)\(meal.label)\(home ? "在家吃" : "不在家吃")")
        .accessibilityHint(row.canEdit ? "点一下切换" : "只能由本人或户主修改")
    }

    private func toggle(_ row: FAScheduleMember, _ meal: MealKind) async {
        guard let i = rows.firstIndex(where: { $0.memberId == row.memberId }) else { return }
        let before = rows[i]
        if dayType == .weekday { rows[i].weekday[meal].toggle() } else { rows[i].weekend[meal].toggle() }
        do {
            try await service.updateSchedule(fid, memberId: row.memberId, weekday: rows[i].weekday, weekend: rows[i].weekend)
            context.menuChanged()
        } catch {
            rows[i] = before
            toast = FAToastState(text: error.faMessage)
        }
    }

    // MARK: - Temporary changes

    private var changesCard: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                FASectionTitle(text: "临时变化")
                Button("+ 添加") { showAddChange = true }
                    .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent).frame(minHeight: 36)
            }
            if changes.isEmpty && !loading {
                Text("来客人、有人出差时在这里登记，那几餐会按新的人数排。").font(.system(size: 13)).foregroundColor(FAColor.ink3)
            }
            ForEach(changes) { c in
                HStack(alignment: .center, spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(c.title) · \(rangeText(c))").font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.ink)
                        Text(subtitle(c)).font(.system(size: 12)).foregroundColor(FAColor.ink3)
                    }
                    Spacer()
                    if c.canDelete {
                        Button("删除") { Task { await delete(c) } }
                            .font(.system(size: 13)).foregroundColor(FAColor.coralInk).frame(minHeight: 36)
                    }
                }
                .padding(.vertical, 4)
            }
        }
        .faCard()
    }

    private func rangeText(_ c: FAMealChange) -> String {
        let meals = c.meals.count == 3 ? "" : " " + c.meals.map(\.label).joined(separator: "、")
        if c.startDate == c.endDate { return "\(FACalendar.weekdayLabel(c.startDate)) \(FACalendar.monthDay(c.startDate))\(meals)" }
        return "\(FACalendar.monthDay(c.startDate)) – \(FACalendar.monthDay(c.endDate))\(meals)"
    }

    private func subtitle(_ c: FAMealChange) -> String {
        var parts: [String] = []
        if let by = c.createdByName { parts.append("\(by)登记") }
        if let note = c.note, !note.isEmpty { parts.append(note) }
        parts.append("过了这几天自动消失")
        return parts.joined(separator: " · ")
    }

    private func delete(_ c: FAMealChange) async {
        do {
            try await service.deleteMealChange(fid, changeId: c.changeId)
            changes.removeAll { $0.changeId == c.changeId }
            context.menuChanged()
            toast = FAToastState(text: "已删除。已经补上的菜不会自动去掉，可以在菜单里撤销调整。")
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }
}
