import SwiftUI

/// iPad shared family device (board 10): the whole week on one landscape screen, 7 days × 3
/// meals, today outlined and past days dimmed. Browsing needs nobody; 喜欢 and 加一道菜 first
/// ask "我是谁" and then continue. No deleting dishes or changing settings here.
/// After 60 s without a touch the chosen person is cleared, with a warning 10 s before;
/// the timer pauses while typing.
struct IPadMenuView: View {
    let binding: FADeviceStore.Binding

    @Environment(\.scenePhase) private var scenePhase
    @State private var week = 0
    @State private var menu: FAWeekMenu?
    @State private var members: [FADeviceMember] = []
    @State private var who: FADeviceMember?
    @State private var picking = false
    @State private var after: PendingAction?
    @State private var addSlot: AddSlot?
    @State private var lastTouch = Date()
    @State private var warnIdle = false
    @State private var error: String?
    @State private var toast: FAToastState?
    @State private var dataEnabled = false
    @State private var showingData = false

    private var service: FAService { FAServices.forDevice(token: binding.deviceToken) }

    private enum PendingAction { case add, like(FAMenuItem) }
    private struct AddSlot: Identifiable { let id = UUID(); let date: String; let meal: MealKind }

    private static let idleLimit: TimeInterval = 60
    private static let idleWarning: TimeInterval = 50

    var body: some View {
        VStack(spacing: 0) {
            header
            if let menu {
                if menu.status == .generated {
                    grid(menu)
                } else {
                    pending(menu)
                }
            } else if let error {
                Spacer()
                Text(error).font(.system(size: 18)).foregroundColor(FAColor.ink2)
                Button("重试") { Task { await load() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 160).padding()
                Spacer()
            } else {
                Spacer(); ProgressView(); Spacer()
            }
            Text("只显示每餐几人吃 · 删菜和改设置请用手机 · 60 秒没操作会先提示，正在输入时不计时")
                .font(.system(size: 13)).foregroundColor(FAColor.ink3).padding(.vertical, 10)
        }
        .padding(.horizontal, 24)
        .background(FAColor.background)
        .contentShape(Rectangle())
        .simultaneousGesture(TapGesture().onEnded { touched() })
        .overlay { if picking { whoPicker } }
        .overlay(alignment: .top) { if warnIdle { idleBanner } }
        .sheet(item: $addSlot, onDismiss: touched) { slot in
            AddDishView(service: service, familyId: binding.familyId, initialWeek: week, initialDate: slot.date,
                        initialMeal: slot.meal, actingMemberId: who?.memberId,
                        title: "\(who?.displayName ?? "") 加一道菜", showTempChangeLink: false) { item in
                toast = FAToastState(text: "已加上\(item.dishName)，记在\(who?.displayName ?? "")名下")
                Task { await load() }
            }
        }
        .faToast($toast)
        .task(id: week) { await load() }
        .fullScreenCover(isPresented: $showingData, onDismiss: { touched(); Task { await loadDevice() } }) {
            IPadFamilyDataView(service: service, familyName: binding.familyName)
        }
        .task(id: scenePhase) { await pollDevice() }
        .task { await idleLoop() }
    }

    // MARK: - Header

    private var header: some View {
        HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 4) {
                Text("\(binding.familyName) · 家庭菜单").font(.system(size: 28, weight: .bold)).foregroundColor(FAColor.ink)
                if let tip = menu?.seasonTip { Text(tip).font(.system(size: 15)).foregroundColor(FAColor.ink2).lineLimit(1) }
            }
            Spacer()
            FASegmented(options: [
                FASegmented<Int>.Option(value: 0, title: "本周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 0))),
                FASegmented<Int>.Option(value: 1, title: "下周", subtitle: week == 1 && menu?.status == .notGenerated ? "待生成" : FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 1))),
            ], selection: $week)
            .frame(width: 280)
            if dataEnabled {
                Button { showingData = true } label: {
                    Label("家庭数据", systemImage: "lock.fill").font(.system(size: 16, weight: .semibold))
                        .padding(.horizontal, 16).frame(minHeight: 52)
                        .foregroundColor(FAColor.accent).background(FAColor.accentSoft).clipShape(Capsule())
                }
                .buttonStyle(.plain)
            }
            Button {
                after = nil
                picking = true
            } label: {
                HStack(spacing: 8) {
                    FAAvatar(text: who?.avatar ?? "?", size: 34, filled: who != nil)
                    Text(who.map { "\($0.displayName) · 切换" } ?? "我是谁").font(.system(size: 16, weight: .semibold)).foregroundColor(FAColor.ink)
                }
                .padding(.horizontal, 14).frame(minHeight: 52)
                .background(Color.white)
                .overlay(Capsule().stroke(FAColor.border, lineWidth: 1.5))
                .clipShape(Capsule())
            }
            .buttonStyle(.plain)
            Button {
                startAdd(date: defaultAddDate, meal: .dinner)
            } label: {
                Label("加一道菜", systemImage: "plus").font(.system(size: 16, weight: .bold))
                    .padding(.horizontal, 18).frame(minHeight: 52)
                    .foregroundColor(.white).background(FAColor.accent).clipShape(Capsule())
            }
            .buttonStyle(.plain)
        }
        .padding(.top, 20)
        .padding(.bottom, 14)
    }

    private var defaultAddDate: String {
        let days = FACalendar.days(ofWeek: FACalendar.weekOf(offset: week))
        return days.contains(FACalendar.today) ? FACalendar.today : (days.first ?? FACalendar.today)
    }

    // MARK: - Week grid

    private func grid(_ menu: FAWeekMenu) -> some View {
        ScrollView {
            Grid(horizontalSpacing: 8, verticalSpacing: 8) {
                GridRow {
                    Color.clear.frame(width: 52, height: 1)
                    ForEach(menu.days) { day in
                        let today = day.date == FACalendar.today
                        VStack(spacing: 2) {
                            Text(FACalendar.weekdayLabel(day.date)).font(.system(size: 15, weight: today ? .bold : .regular))
                            Text(FACalendar.monthDay(day.date)).font(.system(size: 13))
                        }
                        .foregroundColor(today ? FAColor.accent : FACalendar.isPast(day.date) ? FAColor.ink3 : FAColor.ink)
                        .frame(maxWidth: .infinity)
                    }
                }
                ForEach(MealKind.allCases) { meal in
                    GridRow {
                        Text(meal.label).font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.mealBadge(meal).fg)
                            .frame(width: 52)
                        ForEach(menu.days) { day in
                            cell(day.meal(meal), date: day.date)
                        }
                    }
                }
            }
            .padding(.bottom, 8)
        }
    }

    private func cell(_ meal: FAMenuMeal?, date: String) -> some View {
        let past = FACalendar.isPast(date)
        let today = date == FACalendar.today
        return VStack(alignment: .leading, spacing: 4) {
            if let meal {
                Text(meal.headcount == 0 ? "不在家吃" : "\(meal.headcount) 人").font(.system(size: 12)).foregroundColor(FAColor.ink3)
                ForEach(meal.items) { item in
                    Button { like(item) } label: {
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text(item.dishName).font(.system(size: 18)).foregroundColor(FAColor.ink)
                                .lineLimit(2).minimumScaleFactor(0.85).multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                            if likedByWho(item) || item.likeCount > 0 {
                                HStack(spacing: 1) {
                                    Image(systemName: likedByWho(item) ? "heart.fill" : "heart")
                                    if item.likeCount > 0 { Text("\(item.likeCount)") }
                                }
                                .font(.system(size: 11)).foregroundColor(FAColor.accent)
                            }
                        }
                        .frame(minHeight: 30)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(item.dishName)，\(item.likeCount) 人喜欢")
                    .accessibilityHint("点一下喜欢")
                }
                if let a = meal.adjustment { FATag(text: "已按 \(a.headcount) 人调整", style: .added) }
                else if let fam = meal.items.first(where: \.isManual), let t = fam.tagText { FATag(text: t, style: .family) }
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, minHeight: 150, alignment: .topLeading)
        .background(past ? FAColor.divider : Color.white)
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(today ? FAColor.accent : Color.clear, lineWidth: 2))
        .clipShape(RoundedRectangle(cornerRadius: 14))
        .opacity(past ? 0.7 : 1)
        .onLongPressGesture { if let m = meal { startAdd(date: date, meal: m.mealType) } }
    }

    private func pending(_ menu: FAWeekMenu) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("下周菜单待生成").font(.system(size: 22, weight: .bold)).foregroundColor(FAColor.ink)
            Text("\(FACalendar.parseLocal(menu.scheduledGenerateAt).map(FACalendar.generationLabel) ?? "周日 15:00") 自动生成。想吃什么可以先加上，会算进那一餐的道数。")
                .font(.system(size: 16)).foregroundColor(FAColor.ink2)
            ForEach(menu.manualItems) { item in
                Text("\(item.dishName) · \(FACalendar.weekdayLabel(item.date, relative: false)) \(item.mealType.label)\(item.addedBy.map { " · \($0.displayName)" } ?? "")")
                    .font(.system(size: 17)).foregroundColor(FAColor.ink)
            }
            Spacer()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(24)
        .background(Color.white)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    // MARK: - 我是谁

    private var whoPicker: some View {
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea().onTapGesture { picking = false; after = nil }
            VStack(spacing: 20) {
                HStack {
                    Spacer()
                    Button { picking = false; after = nil } label: {
                        Image(systemName: "xmark").font(.system(size: 18, weight: .semibold)).foregroundColor(FAColor.ink3).frame(width: 44, height: 44)
                    }
                    .accessibilityLabel("关闭")
                }
                Text("我是谁？").font(.system(size: 28, weight: .bold)).foregroundColor(FAColor.ink)
                Text(after == nil ? "选一下，加的菜和喜欢会记在你名下" : "选好就接着做，记在你名下")
                    .font(.system(size: 16)).foregroundColor(FAColor.ink2)
                HStack(spacing: 28) {
                    ForEach(members) { m in
                        Button { pick(m) } label: {
                            VStack(spacing: 8) {
                                FAAvatar(text: m.avatar, size: 88, filled: who == m)
                                Text(m.displayName).font(.system(size: 18, weight: .semibold)).foregroundColor(FAColor.ink)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.bottom, 12)
            }
            .padding(28)
            .frame(maxWidth: 720)
            .background(Color.white)
            .clipShape(RoundedRectangle(cornerRadius: 24))
        }
    }

    private var idleBanner: some View {
        HStack(spacing: 16) {
            Text("\(who?.displayName ?? "")，还在吗？10 秒后回到无人状态").font(.system(size: 16, weight: .semibold)).foregroundColor(.white)
            Button("我还在") { touched() }.font(.system(size: 16, weight: .bold)).foregroundColor(Color(hex: 0xFFC9B8))
        }
        .padding(.horizontal, 20).padding(.vertical, 12)
        .background(FAColor.ink.opacity(0.94))
        .clipShape(Capsule())
        .padding(.top, 12)
    }

    // MARK: - Actions

    /// The head turns family data on and off from a phone, so keep checking while the iPad is in use.
    private func pollDevice() async {
        while scenePhase == .active, !Task.isCancelled {
            await loadDevice()
            try? await Task.sleep(nanoseconds: 15_000_000_000)
        }
    }

    private func loadDevice() async {
        guard let me = try? await service.deviceMe() else { return }
        members = me.members
        dataEnabled = me.dataEnabled ?? false
    }

    private func load() async {
        do {
            let m = try await service.weekMenu(familyId: binding.familyId, weekOf: FACalendar.weekOf(offset: week))
            menu = m
            error = nil
            FAMenuCache.save(m, scope: "device-\(binding.familyId)")
        } catch {
            if error.faCode == "UNAUTHORIZED" {
                // The head unbound this iPad.
                FADeviceStore.shared.clear()
                return
            }
            if let cached = FAMenuCache.load(scope: "device-\(binding.familyId)", weekOf: FACalendar.weekOf(offset: week)) {
                menu = cached.menu
                toast = FAToastState(text: "离线 · 显示的是 \(FACalendar.shortTimestamp(cached.savedAt)) 的菜单")
            } else {
                self.error = error.faMessage
            }
        }
    }

    private func likedByWho(_ item: FAMenuItem) -> Bool {
        guard let who else { return false }
        return item.likedBy?.contains { $0.memberId == who.memberId } ?? false
    }

    private func like(_ item: FAMenuItem) {
        touched()
        guard who != nil else {
            after = .like(item)
            picking = true
            return
        }
        Task { await doLike(item) }
    }

    private func doLike(_ item: FAMenuItem) async {
        guard let who else { return }
        let liked = !likedByWho(item)
        do {
            _ = try await service.setLike(item.itemId, liked: liked, actingMemberId: who.memberId)
            toast = FAToastState(text: liked ? "\(who.displayName) 喜欢 \(item.dishName)" : "已取消喜欢")
            await load()
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func startAdd(date: String, meal: MealKind) {
        touched()
        guard who != nil else {
            after = .add
            picking = true
            return
        }
        addSlot = AddSlot(date: date, meal: meal)
    }

    private func pick(_ m: FADeviceMember) {
        who = m
        picking = false
        touched()
        switch after {
        case .add: addSlot = AddSlot(date: defaultAddDate, meal: .dinner)
        case .like(let item): Task { await doLike(item) }
        case nil: break
        }
        after = nil
    }

    private func touched() {
        lastTouch = Date()
        warnIdle = false
    }

    /// Clears the chosen person after 60 s without a touch; never while the add sheet is open.
    private func idleLoop() async {
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard who != nil, addSlot == nil, !picking else { continue }
            let idle = Date().timeIntervalSince(lastTouch)
            if idle >= Self.idleLimit {
                who = nil
                warnIdle = false
            } else if idle >= Self.idleWarning {
                warnIdle = true
            }
        }
    }
}
