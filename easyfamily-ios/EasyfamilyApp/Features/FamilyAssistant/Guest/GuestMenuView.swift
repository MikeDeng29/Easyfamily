import SwiftUI

/// 游客菜单 (boards 5 and 6): no login. Shows the shared city menu (cached per city + week,
/// planned for 3 people). 喜欢 and 加菜 ask to log in, and the action is finished after login.
struct GuestMenuView: View {
    @EnvironmentObject private var session: AuthSession
    @StateObject private var location = LocationManager()
    @State private var city: String? = UserDefaults.standard.string(forKey: "fa.guestCity")
    @State private var cities: [String] = []
    @State private var week = 0
    @State private var selectedDay = FACalendar.today
    @State private var menu: FAWeekMenu?
    @State private var error: String?
    @State private var loading = false
    @State private var showCityPicker = false
    @State private var loginPrompt: LoginPrompt?
    @State private var showLogin = false
    @State private var showBindDevice = false
    @State private var toast: FAToastState?
    @ObservedObject private var links = FADeepLinkCenter.shared
    @State private var inviteCode: InviteCode?

    struct InviteCode: Identifiable { let id: String }

    private let service = FAServices.forGuest()

    struct LoginPrompt: Identifiable {
        let id = UUID()
        let intent: FAGuestIntent?
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    cityRow
                    loginBanner
                    if city == nil {
                        chooseCityCard
                    } else {
                        FASegmented(options: [
                            FASegmented<Int>.Option(value: 0, title: "本周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 0))),
                            FASegmented<Int>.Option(value: 1, title: "下周", subtitle: FACalendar.rangeLabel(weekOf: FACalendar.weekOf(offset: 1))),
                        ], selection: $week)
                        content
                    }
                    if UIDevice.current.userInterfaceIdiom == .pad {
                        Button("设为家庭共享设备") { showBindDevice = true }
                            .buttonStyle(FASecondaryButtonStyle())
                            .padding(.top, 12)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 32)
            }
            .background(FAColor.background)
            .navigationTitle(city.map { "\($0)\(week == 0 ? "本周" : "下周")推荐" } ?? "每周菜单推荐")
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("登录") { loginPrompt = nil; showLogin = true }
                        .font(.system(size: 15, weight: .semibold)).foregroundColor(FAColor.accent)
                }
            }
            .sheet(isPresented: $showCityPicker) {
                CityPickerView(cities: $cities, current: city, showLocate: true, onLocate: { Task { await locate() } }) { pick($0) }
            }
            .sheet(item: $loginPrompt) { prompt in
                GuestLoginSheet(intent: prompt.intent) {
                    FAGuestIntent.save(prompt.intent)
                    loginPrompt = nil
                    showLogin = true
                }
                .presentationDetents([.medium])
            }
            .fullScreenCover(isPresented: $showLogin) {
                LoginView()
                    .environmentObject(session)
                    .overlay(alignment: .topTrailing) {
                        Button { showLogin = false } label: {
                            Image(systemName: "xmark.circle.fill").font(.system(size: 28)).foregroundStyle(.white.opacity(0.9))
                        }
                        .padding(16)
                        .accessibilityLabel("先随便看看")
                    }
            }
            .fullScreenCover(isPresented: $showBindDevice) {
                DeviceBindView()
            }
            .sheet(item: $inviteCode) { invite in
                GuestInviteSheet(code: invite.id, service: service, onLogin: {
                    // Keep the link pending: after login it comes up in the invitation prompt.
                    links.afterLogin = .invite(code: invite.id)
                    inviteCode = nil
                    showLogin = true
                }, onClose: { inviteCode = nil })
                .presentationDetents([.medium])
            }
            .onReceive(links.$pending) { link in
                switch link {
                case .invite(let code):
                    links.pending = nil
                    inviteCode = InviteCode(id: code)
                case .bindDevice:
                    // Left pending: binding runs once the 户主 has logged in.
                    toast = FAToastState(text: "登录户主的账号后就能绑定这台 iPad", actionTitle: "登录") { showLogin = true }
                case nil:
                    break
                }
            }
            .faToast($toast)
            .task(id: "\(city ?? "")-\(week)") { await load() }
            .task { cities = (try? await service.cities()) ?? [] }
        }
    }

    // MARK: - Pieces

    private var cityRow: some View {
        Button { showCityPicker = true } label: {
            HStack(spacing: 6) {
                Image(systemName: "mappin.and.ellipse").font(.system(size: 13)).foregroundColor(FAColor.accent)
                Text(city ?? "还没选城市").font(.system(size: 13)).foregroundColor(FAColor.ink)
                Text("切换城市").font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.accent)
            }
            .padding(.horizontal, 12).frame(minHeight: 32)
            .background(FAColor.accentSoft).clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }

    private var loginBanner: some View {
        Button { loginPrompt = LoginPrompt(intent: nil) } label: {
            HStack {
                (Text("登录后按你家几个人吃来排").bold() + Text(city.map { " · 现在是\($0)通用菜单" } ?? ""))
                    .font(.system(size: 13)).foregroundColor(FAColor.ink)
                Spacer()
                Image(systemName: "chevron.right").font(.system(size: 11, weight: .semibold)).foregroundColor(FAColor.ink3)
            }
            .padding(12)
            .background(FAColor.amberSoft)
            .clipShape(RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
    }

    private var chooseCityCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("先选一个城市").font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.ink)
            Text("按城市的时令和口味推荐一周三餐。只用来选菜，不记录位置。").font(.system(size: 13)).foregroundColor(FAColor.ink2)
            HStack(spacing: 10) {
                Button("用当前位置") { Task { await locate() } }.buttonStyle(FAPrimaryButtonStyle())
                Button("手动选") { showCityPicker = true }.buttonStyle(FASecondaryButtonStyle())
            }
        }
        .faCard()
    }

    @ViewBuilder
    private var content: some View {
        if loading && menu == nil {
            ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
        } else if let error, menu == nil {
            VStack(spacing: 10) {
                Text(error).font(.system(size: 14)).foregroundColor(FAColor.ink2)
                Button("重试") { Task { await load() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 120)
            }
            .frame(maxWidth: .infinity).padding(.top, 40)
        } else if let m = menu, m.status == .generated {
            if let tip = m.seasonTip {
                Text(tip).font(.system(size: 13)).foregroundColor(FAColor.ink2)
                    .padding(12).frame(maxWidth: .infinity, alignment: .leading)
                    .background(FAColor.amberSoft).clipShape(RoundedRectangle(cornerRadius: 12))
            }
            FADayStrip(days: FACalendar.days(ofWeek: m.weekOf), selected: $selectedDay)
            if let day = m.day(selectedDay) {
                ForEach(day.meals) { meal in mealCard(meal, date: day.date) }
            }
        } else if menu != nil {
            FANote(text: "下周的推荐周日 15:00 以后才有，先看看本周吧。")
        }
    }

    private func mealCard(_ meal: FAMenuMeal, date: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(meal.mealType.label).font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.mealBadge(meal.mealType).fg)
                Text(meal.mealType == .breakfast ? "2 样" : "按 3 人 · \(meal.items.count) 道").font(.system(size: 12)).foregroundColor(FAColor.ink3)
                Spacer()
            }
            .padding(.bottom, 4)
            ForEach(meal.items) { item in
                HStack(spacing: 8) {
                    Text(item.dishName).font(.system(size: 15)).foregroundColor(FAColor.ink)
                    if let t = item.tagText { FATag(text: t) }
                    Spacer()
                    Button {
                        loginPrompt = LoginPrompt(intent: FAGuestIntent(action: .like, date: date, meal: meal.mealType, dishName: item.dishName))
                    } label: {
                        Image(systemName: "heart").font(.system(size: 15, weight: .semibold)).foregroundColor(FAColor.ink3)
                            .frame(width: 44, height: 44)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("喜欢\(item.dishName)（需要登录）")
                }
            }
        }
        .faCard()
    }

    // MARK: - Actions

    private func load() async {
        guard let city else { return }
        loading = true
        defer { loading = false }
        do {
            let m = try await service.guestMenu(city: city, weekOf: FACalendar.weekOf(offset: week))
            menu = m
            error = nil
            FAMenuCache.save(m, scope: "guest-\(city)")
            let days = FACalendar.days(ofWeek: m.weekOf)
            if !days.contains(selectedDay) { selectedDay = days.contains(FACalendar.today) ? FACalendar.today : days[0] }
        } catch {
            if let cached = FAMenuCache.load(scope: "guest-\(city)", weekOf: FACalendar.weekOf(offset: week)) {
                menu = cached.menu
                toast = FAToastState(text: "离线 · 显示的是 \(FACalendar.shortTimestamp(cached.savedAt)) 的菜单")
            } else {
                self.error = error.faMessage
            }
        }
    }

    private func pick(_ c: String) {
        city = c
        UserDefaults.standard.set(c, forKey: "fa.guestCity")
        menu = nil
    }

    private func locate() async {
        switch await location.fetchCity() {
        case .success(let raw):
            let name = raw.replacingOccurrences(of: "市", with: "")
            if cities.isEmpty || cities.contains(name) {
                pick(name)
            } else {
                toast = FAToastState(text: "\(name)暂时还没有推荐，先手动选一个附近的城市")
                showCityPicker = true
            }
        case .failure(let e):
            toast = FAToastState(text: e.localizedDescription)
            showCityPicker = true
        }
    }
}

/// 游客操作时的登录提示 (board 6).
struct GuestLoginSheet: View {
    let intent: FAGuestIntent?
    let onLogin: () -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(intent?.action == .like ? "登录后接着点喜欢" : "登录后按你家来排")
                .font(.system(size: 20, weight: .bold)).foregroundColor(FAColor.ink)
            if let i = intent {
                HStack {
                    Text("\(i.dishName) · \(FACalendar.weekdayLabel(i.date))\(i.meal.label)").font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.ink)
                    Spacer()
                    Text("登录后自动记上").font(.system(size: 12)).foregroundColor(FAColor.coralInk)
                }
                .padding(12).background(FAColor.accentSoft).clipShape(RoundedRectangle(cornerRadius: 12))
            }
            VStack(alignment: .leading, spacing: 6) {
                bullet("菜单按你家的城市和几个人吃来排")
                bullet("家人加的菜、点的喜欢，全家都看得到")
                bullet("家人邀请过你？登录后先看邀请，不会重复建家")
            }
            Spacer(minLength: 0)
            Button("手机号登录", action: onLogin).buttonStyle(FAPrimaryButtonStyle())
            Button("先随便看看") { dismiss() }
                .font(.system(size: 15, weight: .semibold)).foregroundColor(FAColor.ink2).frame(maxWidth: .infinity, minHeight: 44)
        }
        .padding(24)
    }

    private func bullet(_ t: String) -> some View {
        HStack(alignment: .top, spacing: 6) {
            Text("•").foregroundColor(FAColor.accent)
            Text(t).font(.system(size: 14)).foregroundColor(FAColor.ink2)
        }
    }
}
