import SwiftUI

/// 家庭菜单 (boards 1, 13, 14): this week / next week, one day at a time, each meal with its
/// headcount and dishes. Next week shows 待生成 until Sunday 15:00.
struct FamilyMenuView: View {
    @EnvironmentObject private var context: FamilyContext
    @StateObject private var vm: FamilyMenuViewModel
    @State private var showAdd = false
    @State private var addDefaults: (date: String, meal: MealKind)?
    @State private var undoTarget: (meal: FAMenuMeal, date: String)?

    @MainActor
    init(service: FAService, familyId: String?) {
        _vm = StateObject(wrappedValue: FamilyMenuViewModel(service: service, familyId: familyId))
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                preferencesChip
                FASegmented(options: vm.weekOptions, selection: $vm.week)
                if let offline = vm.offlineSince { offlineBanner(offline) }
                content
            }
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 32)
        }
        .background(FAColor.background)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 0) {
                    Text("家庭菜单").font(.system(size: 17, weight: .bold)).foregroundColor(FAColor.ink)
                    if let name = context.current?.name {
                        Text(name).font(.system(size: 11)).foregroundColor(FAColor.ink3)
                    }
                }
            }
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                NavigationLink {
                    MealSettingsView(service: context.service, familyId: context.current?.familyId)
                } label: {
                    Label("谁在家吃饭", systemImage: "person.2")
                        .labelStyle(.titleAndIcon)
                        .font(.system(size: 13))
                }
                Button {
                    addDefaults = nil
                    showAdd = true
                } label: {
                    Image(systemName: "plus.circle.fill").font(.system(size: 22)).foregroundColor(FAColor.accent)
                }
                .disabled(vm.readOnly)
                .accessibilityLabel("添加菜品")
            }
        }
        .sheet(isPresented: $showAdd, onDismiss: { Task { await vm.load() } }) {
            AddDishView(service: context.service, familyId: context.current?.familyId,
                        initialWeek: vm.week, initialDate: addDefaults?.date ?? defaultAddDate,
                        initialMeal: addDefaults?.meal ?? .dinner, actingMemberId: nil)
        }
        .confirmationDialog(undoTitle, isPresented: Binding(get: { undoTarget != nil }, set: { if !$0 { undoTarget = nil } }),
                            titleVisibility: .visible, presenting: undoTarget) { target in
            Button("撤销调整", role: .destructive) {
                if let id = target.meal.adjustment?.adjustmentId { Task { await vm.undoAdjustment(id) } }
            }
            Button("保留", role: .cancel) {}
        } message: { target in
            Text(undoMessage(target.meal))
        }
        .faToast($vm.toast)
        .refreshable { await vm.load() }
        .task {
            vm.setFamily(context.current?.familyId)
            await vm.load()
        }
        .onChange(of: context.current?.familyId) { _, id in vm.setFamily(id) }
        .onChange(of: context.menuRevision) { _, _ in Task { await vm.load() } }
    }

    private var defaultAddDate: String {
        let days = FACalendar.days(ofWeek: vm.weekOf)
        return days.contains(vm.selectedDay) ? vm.selectedDay : (days.first ?? FACalendar.today)
    }

    // MARK: - Header pieces

    private var preferencesChip: some View {
        NavigationLink {
            PreferencesView(service: context.service, familyId: context.current?.familyId ?? "")
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "fork.knife").font(.system(size: 13)).foregroundColor(FAColor.accent)
                Text(preferenceText).font(.system(size: 13)).foregroundColor(FAColor.ink)
                Image(systemName: "chevron.right").font(.system(size: 11, weight: .semibold)).foregroundColor(FAColor.ink3)
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 32)
            .background(FAColor.accentSoft)
            .clipShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("饮食偏好：\(preferenceText)")
    }

    private var preferenceText: String {
        guard let m = vm.menu else { return "饮食偏好" }
        let cuisines = (m.cuisines ?? []).prefix(2).map { $0.replacingOccurrences(of: "菜", with: "") }
        return cuisines.isEmpty ? m.city : "\(m.city) · \(cuisines.joined(separator: " / "))口味"
    }

    private func offlineBanner(_ since: Date) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Label("离线 · 显示的是 \(FACalendar.shortTimestamp(since)) 的菜单", systemImage: "wifi.slash")
                .font(.system(size: 13, weight: .semibold))
                .foregroundColor(FAColor.ink)
            Text("能看不能改：喜欢、加菜、换一道在联网后再用。")
                .font(.system(size: 12)).foregroundColor(FAColor.ink2)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(FAColor.track)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    // MARK: - Content by state

    @ViewBuilder
    private var content: some View {
        if vm.generating {
            generatingCard
        } else if vm.loading && vm.menu == nil {
            ProgressView().frame(maxWidth: .infinity).padding(.top, 60)
        } else if let error = vm.error, vm.menu == nil {
            errorCard(error)
        } else if let menu = vm.menu {
            if let tip = menu.seasonTip, !tip.isEmpty { seasonCard(tip) }
            if vm.generateFailed || menu.status == .failed {
                failedCard
                if !menu.manualItems.isEmpty { addedList(menu) }
            } else if menu.status == .notGenerated {
                pendingCard(menu)
                addedList(menu)
            } else {
                FADayStrip(days: FACalendar.days(ofWeek: menu.weekOf), selected: $vm.selectedDay)
                if let day = menu.day(vm.selectedDay) {
                    ForEach(day.meals) { meal in mealSection(meal, date: day.date) }
                }
            }
        }
    }

    private func seasonCard(_ tip: String) -> some View {
        Text(tip)
            .font(.system(size: 13))
            .foregroundColor(FAColor.ink2)
            .lineSpacing(2)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(FAColor.amberSoft)
            .clipShape(RoundedRectangle(cornerRadius: 14))
    }

    private func pendingCard(_ menu: FAWeekMenu) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(vm.week == 0 ? "本周菜单还没排" : "下周菜单待生成").font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.ink)
            Text(pendingText(menu))
                .font(.system(size: 13)).foregroundColor(FAColor.ink2).lineSpacing(2)
                .fixedSize(horizontal: false, vertical: true)
            if menu.canGenerateNow ?? true {
                Button("现在生成") { Task { await vm.generate() } }
                    .buttonStyle(FAPrimaryButtonStyle(enabled: !vm.readOnly))
                    .disabled(vm.readOnly)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.white)
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(FAColor.border, style: StrokeStyle(lineWidth: 1.5, dash: [5, 4])))
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private func pendingText(_ menu: FAWeekMenu) -> String {
        let when = FACalendar.parseLocal(menu.scheduledGenerateAt).map(FACalendar.generationLabel) ?? "周日 15:00"
        return "\(when) 会自动生成。现在生成，会按“谁在家吃饭”里登记的人数，以及下面已经加的菜来排。"
    }

    private func addedList(_ menu: FAWeekMenu) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("已经加的菜（会算进那一餐的道数）").font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.ink2)
            ForEach(menu.manualItems) { item in
                HStack(spacing: 8) {
                    Text(item.dishName).font(.system(size: 15)).foregroundColor(FAColor.ink)
                    Text("\(FACalendar.weekdayLabel(item.date, relative: false)) \(FACalendar.monthDay(item.date)) \(item.mealType.label)")
                        .font(.system(size: 12)).foregroundColor(FAColor.ink3)
                    Spacer()
                    if let t = item.tagText { FATag(text: t, style: .family) }
                }
                .frame(minHeight: 32)
            }
            if menu.manualItems.isEmpty {
                Text("还没有。想吃什么可以先加上。").font(.system(size: 13)).foregroundColor(FAColor.ink3)
            }
            Button {
                addDefaults = nil
                showAdd = true
            } label: {
                Text("+ 再加一道想吃的菜").font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent)
                    .frame(minHeight: 44)
            }
            .disabled(vm.readOnly)
        }
        .faCard()
    }

    private var generatingCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 12) {
                ProgressView()
                VStack(alignment: .leading, spacing: 2) {
                    Text("正在排\(vm.week == 0 ? "本周" : "下周")菜单…").font(.system(size: 15, weight: .bold)).foregroundColor(FAColor.ink)
                    Text("按“谁在家吃饭”的人数和已加的菜，约 10 秒").font(.system(size: 12)).foregroundColor(FAColor.ink2)
                }
            }
            ForEach(0..<3, id: \.self) { _ in
                RoundedRectangle(cornerRadius: 12).fill(FAColor.track).frame(height: 64)
            }
        }
        .faCard()
        .accessibilityElement(children: .combine)
    }

    private var failedCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(vm.week == 0 ? "本周" : "下周")菜单没排好").font(.system(size: 15, weight: .bold)).foregroundColor(FAColor.ink)
                    Text("可能是网络不稳。家人加的菜都还在，重试不会重复加。").font(.system(size: 12)).foregroundColor(FAColor.ink2)
                }
            } icon: {
                Image(systemName: "exclamationmark.triangle.fill").foregroundColor(FAColor.amberInk)
            }
            HStack(spacing: 10) {
                Button("重试") { Task { await vm.generate() } }.buttonStyle(FAPrimaryButtonStyle())
                if vm.week == 1 {
                    Button("先看本周") { vm.week = 0 }.buttonStyle(FASecondaryButtonStyle())
                }
            }
        }
        .faCard()
    }

    private func errorCard(_ text: String) -> some View {
        VStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle").font(.system(size: 28)).foregroundColor(FAColor.amberInk)
            Text(text).font(.system(size: 14)).foregroundColor(FAColor.ink2).multilineTextAlignment(.center)
            Button("重试") { Task { await vm.load() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 140)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 48)
    }

    // MARK: - Meal

    private func mealSection(_ meal: FAMenuMeal, date: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Text(meal.mealType.label).font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.mealBadge(meal.mealType).fg)
                Text(meal.countLabel).font(.system(size: 12)).foregroundColor(FAColor.ink3)
                Spacer()
                NavigationLink {
                    MealSettingsView(service: context.service, familyId: context.current?.familyId)
                } label: {
                    HStack(spacing: 2) {
                        Text(meal.headcount == 0 ? "没人在家" : "\(meal.headcount) 人吃")
                        Image(systemName: "chevron.right").font(.system(size: 10, weight: .semibold))
                    }
                    .font(.system(size: 13)).foregroundColor(FAColor.ink2)
                    .frame(minHeight: 32)
                }
                .accessibilityLabel("\(meal.mealType.label) \(meal.headcount) 人吃，修改")
            }
            .padding(.bottom, 4)

            if let adj = meal.adjustment, !meal.isPast {
                HStack {
                    Text("已按 \(adj.headcount) 人调整，加了 \(adj.addedItemIds.count) 道").font(.system(size: 13)).foregroundColor(FAColor.violetInk)
                    Spacer()
                    Button("撤销") { undoTarget = (meal, date) }
                        .font(.system(size: 13, weight: .bold)).foregroundColor(FAColor.violetInk)
                        .frame(minHeight: 36)
                        .disabled(vm.readOnly)
                }
                .padding(.horizontal, 10)
                .background(FAColor.violetSoft)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .padding(.bottom, 6)
            } else if meal.needsTopUp && !vm.readOnly {
                HStack {
                    Text("这餐 \(meal.headcount) 人吃，现在 \(meal.items.count) 道").font(.system(size: 13)).foregroundColor(FAColor.amberInk)
                    Spacer()
                    Button("按人数补菜") { Task { await vm.topUp(date: date, meal: meal.mealType) } }
                        .font(.system(size: 13, weight: .bold)).foregroundColor(FAColor.amberInk)
                        .frame(minHeight: 36)
                }
                .padding(.horizontal, 10)
                .background(FAColor.amberSoft)
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .padding(.bottom, 6)
            }

            if meal.items.isEmpty {
                Text(meal.headcount == 0 ? "这餐不在家吃" : "还没有菜")
                    .font(.system(size: 14)).foregroundColor(FAColor.ink3).frame(minHeight: 40)
            }
            ForEach(Array(meal.items.enumerated()), id: \.element.id) { index, item in
                HStack(spacing: 8) {
                    NavigationLink {
                        DishDetailView(service: context.service, itemId: item.itemId, readOnly: vm.readOnly) {
                            Task { await vm.load() }
                        }
                    } label: {
                        HStack(spacing: 8) {
                            Text(item.dishName).font(.system(size: 15)).foregroundColor(FAColor.ink).lineLimit(1)
                            if let tag = item.tag(in: meal) { FATag(text: tag.0, style: tag.1) }
                            Spacer(minLength: 0)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    FALikeButton(count: item.likeCount, liked: item.likedByMe, name: item.dishName) {
                        Task { await vm.toggleLike(item) }
                    }
                    .disabled(vm.readOnly)
                }
                if index < meal.items.count - 1 { Divider().overlay(FAColor.divider) }
            }
        }
        .faCard(padding: 14)
        .opacity(meal.isPast ? 0.75 : 1)
    }

    private var undoTitle: String {
        guard let t = undoTarget else { return "" }
        return "撤销\(FACalendar.weekdayLabel(t.date))\(t.meal.mealType.label)的调整？"
    }

    private func undoMessage(_ meal: FAMenuMeal) -> String {
        guard let adj = meal.adjustment else { return "" }
        let added = vm.itemsAdded(adj.addedItemIds, in: meal).map(\.dishName)
        let kept = meal.items.count - added.count
        return "• 移出新增的 \(added.count) 道：\(added.joined(separator: "、"))\n• 原来的 \(kept) 道保留，分量仍按 \(meal.headcount) 人\n• 人数登记不变，要改去“谁在家吃饭”"
    }
}
