import SwiftUI

/// iPad shared family device: opens straight on the family's week, with no login. Browsing needs
/// nobody; 喜欢 and 加一道菜 first ask "我是谁" and then continue. No deleting dishes or changing
/// settings here. Full screen hides the header and system bars, keeps the screen on, and is
/// remembered, so a kitchen iPad comes back to it.
/// After 60 s without a touch the chosen person is cleared, with a warning 10 s before;
/// the timer pauses while typing.
struct IPadMenuView: View {
    let binding: FADeviceStore.Binding

    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("faBoardFullScreen") private var fullScreen = false
    @State private var week = 0
    @State private var menu: FAWeekMenu?
    @State private var today = FACalendar.today
    @State private var menuLoadedAt = Date()
    @State private var offlineSince: String?
    @State private var members: [FADeviceMember] = []
    @State private var who: FADeviceMember?
    @State private var picking = false
    @State private var after: PendingAction?
    @State private var opened: MealRef?
    @State private var recipe: FAMenuItem?
    @State private var addSlot: AddSlot?
    @State private var lastTouch = Date()
    @State private var warnIdle = false
    @State private var error: String?
    @State private var toast: FAToastState?
    @State private var dataEnabled = false
    @State private var showingData = false

    private var service: FAService { FAServices.forDevice(token: binding.deviceToken) }
    private var cacheScope: String { "device-\(binding.familyId)" }

    private enum PendingAction { case add(AddSlot), like(FAMenuItem) }
    private struct AddSlot: Identifiable { let id = UUID(); let date: String; let meal: MealKind }
    private struct MealRef: Equatable { let date: String; let meal: MealKind }

    private static let idleLimit: TimeInterval = 60
    private static let idleWarning: TimeInterval = 50
    /// The board stays open for days, so fetch what others changed on their phones.
    private static let menuRefresh: TimeInterval = 300

    var body: some View {
        GeometryReader { geo in
            VStack(spacing: fullScreen ? 8 : 12) {
                if fullScreen { fullScreenBar } else { header(wide: geo.size.width >= 1000) }
                if let menu {
                    if menu.status != .generated { pendingBanner(menu) }
                    IPadWeekBoard(menu: menu, today: today, open: open) { step in
                        touched()
                        week = min(1, max(0, week + step))
                    }
                } else {
                    placeholder
                }
            }
            .padding(.horizontal, fullScreen ? 12 : 20)
            .padding(.top, fullScreen ? 10 : 14)
            .padding(.bottom, 12)
        }
        .ignoresSafeArea(.container, edges: fullScreen ? .all : [])
        .background(FAColor.background.ignoresSafeArea())
        .contentShape(Rectangle())
        .simultaneousGesture(TapGesture().onEnded { touched() })
        .statusBarHidden(fullScreen)
        .persistentSystemOverlays(fullScreen ? .hidden : .automatic)
        .overlay { mealPanel }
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
        .sheet(item: $recipe, onDismiss: touched) { item in
            NavigationStack {
                DishDetailView(service: service, itemId: item.itemId, readOnly: true)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { recipe = nil } } }
            }
        }
        .faToast($toast)
        .task(id: week) { await showWeek() }
        .fullScreenCover(isPresented: $showingData, onDismiss: { touched(); Task { await loadDevice() } }) {
            IPadFamilyDataView(service: service, familyName: binding.familyName)
        }
        .task(id: scenePhase) { await pollDevice() }
        .task { await idleLoop() }
        .onAppear { keepAwake(fullScreen) }
        .onChange(of: fullScreen) { _, on in keepAwake(on) }
        .onDisappear { keepAwake(false) }
    }

    /// A board on the kitchen counter shouldn't go dark while someone is reading it.
    private func keepAwake(_ on: Bool) { UIApplication.shared.isIdleTimerDisabled = on }

    // MARK: - Header

    @ViewBuilder
    private func header(wide: Bool) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if wide {
                HStack(spacing: 12) {
                    title
                    Spacer(minLength: 8)
                    weekSwitch.frame(width: 260)
                    if dataEnabled { dataButton }
                    whoButton
                    addButton
                    fullScreenButton
                }
            } else {
                HStack(spacing: 12) {
                    title
                    Spacer(minLength: 8)
                    whoButton
                    fullScreenButton
                }
                HStack(spacing: 12) {
                    weekSwitch.frame(maxWidth: 320)
                    Spacer(minLength: 0)
                    if dataEnabled { dataButton }
                    addButton
                }
            }
            if let tip = menu?.seasonTip, !tip.isEmpty {
                Label(tip, systemImage: "leaf").font(.system(size: 15)).foregroundColor(FAColor.ink2)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private var title: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(binding.familyName).font(.system(size: 28, weight: .bold)).foregroundColor(FAColor.ink)
                .lineLimit(1).minimumScaleFactor(0.7)
            Text(offlineSince.map { "离线 · \($0) 的菜单" } ?? FACalendar.longToday())
                .font(.system(size: 15)).foregroundColor(offlineSince == nil ? FAColor.ink2 : FAColor.amberInk).lineLimit(1)
        }
    }

    private var weekSwitch: some View {
        FASegmented(options: [
            FASegmented<Int>.Option(value: 0, title: "本周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 0))),
            FASegmented<Int>.Option(value: 1, title: "下周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 1))),
        ], selection: $week)
    }

    private var dataButton: some View {
        Button { showingData = true } label: {
            Label("家庭数据", systemImage: "lock.fill").font(.system(size: 16, weight: .semibold)).fixedSize()
                .padding(.horizontal, 16).frame(minHeight: 52)
                .foregroundColor(FAColor.accent).background(FAColor.accentSoft).clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private var whoButton: some View {
        Button(action: chooseWho) {
            HStack(spacing: 8) {
                FAAvatar(text: who?.avatar ?? "?", size: 34, filled: who != nil)
                Text(who?.displayName ?? "我是谁").font(.system(size: 16, weight: .semibold)).foregroundColor(FAColor.ink).fixedSize()
            }
            .padding(.leading, 9).padding(.trailing, 16).frame(minHeight: 52)
            .background(Color.white)
            .clipShape(Capsule())
            .overlay(Capsule().strokeBorder(FAColor.border, lineWidth: 1.5))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(who.map { "现在是\($0.displayName)，点一下换人" } ?? "我是谁")
    }

    private var addButton: some View {
        Button { startAdd(date: defaultAddDate, meal: .dinner) } label: {
            Label("加一道菜", systemImage: "plus").font(.system(size: 16, weight: .bold)).fixedSize()
                .padding(.horizontal, 18).frame(minHeight: 52)
                .foregroundColor(.white).background(FAColor.accent).clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private var fullScreenButton: some View {
        Button { setFullScreen(true) } label: {
            Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: 18, weight: .semibold))
                .foregroundColor(FAColor.ink).frame(width: 52, height: 52)
                .background(FAColor.track).clipShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("全屏")
    }

    /// Full screen keeps everything in one slim row.
    private var fullScreenBar: some View {
        HStack(spacing: 10) {
            HStack(spacing: 4) {
                ForEach([0, 1], id: \.self) { w in
                    Button { week = w } label: {
                        Text(w == 0 ? "本周" : "下周").font(.system(size: 17, weight: .bold))
                            .foregroundColor(week == w ? FAColor.accent : FAColor.ink3)
                            .padding(.horizontal, 14).frame(minHeight: 44)
                            .background(week == w ? FAColor.accentSoft : Color.clear).clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(week == w ? [.isSelected] : [])
                }
            }
            Text(offlineSince.map { "离线 · \($0) 的菜单" } ?? FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: week)))
                .font(.system(size: 15)).foregroundColor(offlineSince == nil ? FAColor.ink2 : FAColor.amberInk).lineLimit(1)
            Spacer(minLength: 8)
            Button(action: chooseWho) {
                FAAvatar(text: who?.avatar ?? "?", size: 36, filled: who != nil).frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(who.map { "现在是\($0.displayName)，点一下换人" } ?? "我是谁")
            barButton("plus", "加一道菜") { startAdd(date: defaultAddDate, meal: .dinner) }
            barButton("arrow.down.right.and.arrow.up.left", "退出全屏") { setFullScreen(false) }
        }
        .frame(height: 44)
        .padding(.horizontal, 4)
    }

    private func barButton(_ icon: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 17, weight: .semibold)).foregroundColor(FAColor.ink)
                .frame(width: 44, height: 44).background(FAColor.track).clipShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    private func setFullScreen(_ on: Bool) {
        touched()
        withAnimation(.easeInOut(duration: 0.25)) { fullScreen = on }
    }

    private var defaultAddDate: String {
        let days = FACalendar.days(ofWeek: FACalendar.weekOf(offset: week))
        return days.contains(today) ? today : (days.first ?? today)
    }

    // MARK: - Board

    @ViewBuilder
    private var placeholder: some View {
        Spacer()
        if let error {
            Text(error).font(.system(size: 18)).foregroundColor(FAColor.ink2)
            Button("重试") { Task { await load() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 160)
        } else {
            ProgressView()
        }
        Spacer()
    }

    /// The board stays usable before the week is generated: dishes can already be added to it.
    private func pendingBanner(_ menu: FAWeekMenu) -> some View {
        let when = FACalendar.parseLocal(menu.scheduledGenerateAt).map(FACalendar.generationLabel) ?? "周日 15:00"
        let text = menu.status == .failed ? "菜单还没排好，稍后会自动再试。想吃的菜可以先加上。"
            : week == 0 ? "本周菜单还没生成。想吃的菜可以先加上。"
            : "\(when) 自动生成下周菜单。想吃的菜可以先加上，会算进那一餐。"
        return Label(text, systemImage: "clock").font(.system(size: 16)).foregroundColor(FAColor.amberInk)
            .padding(.horizontal, 16).padding(.vertical, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(FAColor.amberSoft).clipShape(RoundedRectangle(cornerRadius: 14))
    }

    @ViewBuilder
    private var mealPanel: some View {
        if let ref = opened, let meal = menu?.day(ref.date)?.meal(ref.meal) {
            IPadMealPanel(date: ref.date, meal: meal, isLiked: likedByWho, like: like,
                          recipe: { touched(); recipe = $0 },
                          add: { startAdd(date: ref.date, meal: ref.meal) },
                          close: { touched(); opened = nil })
        }
    }

    private func open(date: String, meal: MealKind) {
        touched()
        opened = MealRef(date: date, meal: meal)
    }

    private func chooseWho() {
        touched()
        after = nil
        picking = true
    }

    // MARK: - 我是谁

    private var whoPicker: some View {
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea().onTapGesture { picking = false; after = nil }
            VStack(spacing: 20) {
                Text("我是谁？").font(.system(size: 28, weight: .bold)).foregroundColor(FAColor.ink)
                Text(after == nil ? "选一下，加的菜和喜欢会记在你名下" : "选好就接着做，记在你名下")
                    .font(.system(size: 16)).foregroundColor(FAColor.ink2)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 16), count: min(max(members.count, 1), 5)), spacing: 20) {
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
            .padding(.top, 8)
            .frame(maxWidth: 720)
            .overlay(alignment: .topTrailing) {
                Button { picking = false; after = nil } label: {
                    Image(systemName: "xmark").font(.system(size: 18, weight: .semibold)).foregroundColor(FAColor.ink2)
                        .frame(width: 48, height: 48).background(FAColor.track).clipShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("关闭")
                .padding(20)
            }
            .background(Color.white)
            .clipShape(RoundedRectangle(cornerRadius: 24))
            .padding(24)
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
    /// The same loop moves the board on at midnight and refreshes the menu.
    private func pollDevice() async {
        while scenePhase == .active, !Task.isCancelled {
            await loadDevice()
            let dayChanged = today != FACalendar.today
            if dayChanged {
                today = FACalendar.today
                opened = nil
                week = 0
            }
            if dayChanged || Date().timeIntervalSince(menuLoadedAt) > Self.menuRefresh { await load() }
            try? await Task.sleep(nanoseconds: 15_000_000_000)
        }
    }

    private func loadDevice() async {
        guard let me = try? await service.deviceMe() else { return }
        members = me.members
        dataEnabled = me.dataEnabled ?? false
    }

    /// Switches weeks: shows the saved copy at once, then the server's.
    private func showWeek() async {
        let weekOf = FACalendar.weekOf(offset: week)
        if menu?.weekOf != weekOf {
            opened = nil
            error = nil
            toast = nil
            menu = FAMenuCache.load(scope: cacheScope, weekOf: weekOf)?.menu
        }
        await load()
    }

    private func load() async {
        let weekOf = FACalendar.weekOf(offset: week)
        do {
            let m = try await service.weekMenu(familyId: binding.familyId, weekOf: weekOf)
            FAMenuCache.save(m, scope: cacheScope)
            guard weekOf == FACalendar.weekOf(offset: week) else { return }
            menu = m
            menuLoadedAt = Date()
            error = nil
            offlineSince = nil
        } catch {
            if error.faCode == "UNAUTHORIZED" {
                // The head unbound this iPad.
                FADeviceStore.shared.clear()
                return
            }
            guard !Task.isCancelled, weekOf == FACalendar.weekOf(offset: week) else { return }
            menuLoadedAt = Date()
            if let cached = FAMenuCache.load(scope: cacheScope, weekOf: weekOf) {
                menu = cached.menu
                offlineSince = FACalendar.shortTimestamp(cached.savedAt)
            } else {
                menu = nil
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
        let slot = AddSlot(date: date, meal: meal)
        guard who != nil else {
            after = .add(slot)
            picking = true
            return
        }
        addSlot = slot
    }

    private func pick(_ m: FADeviceMember) {
        who = m
        picking = false
        touched()
        switch after {
        case .add(let slot): addSlot = slot
        case .like(let item): Task { await doLike(item) }
        case nil: break
        }
        after = nil
    }

    private func touched() {
        lastTouch = Date()
        warnIdle = false
    }

    /// Clears the chosen person after 60 s without a touch; never while the add or recipe sheet is open.
    private func idleLoop() async {
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard who != nil, addSlot == nil, recipe == nil, !picking else { continue }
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
