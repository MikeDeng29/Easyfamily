import SwiftUI

struct MainTabView: View {
    @State private var selectedTab: Int = 0
    @StateObject private var familyContext: FamilyContext
    @State private var guestIntentMessage: FAToastState?
    @ObservedObject private var links = FADeepLinkCenter.shared
    @State private var bindCode: String?

    @MainActor
    init(session: AuthSession) {
        _familyContext = StateObject(wrappedValue: FamilyContext(service: FAServices.forUser(session)))
    }

    var body: some View {
        TabView(selection: $selectedTab) {
            HomeView(selectedTab: $selectedTab)
                .tabItem { Label("首页", systemImage: "house.fill") }
                .tag(0)

            ChatView()
                .tabItem { Label("对话", systemImage: "bubble.left.and.bubble.right.fill") }
                .tag(1)

            MineView()
                .tabItem { Label("我的", systemImage: "person.crop.circle") }
                .tag(2)
        }
        .tint(AppPalette.coral)
        .environmentObject(familyContext)
        .faToast($guestIntentMessage)
        .sheet(isPresented: Binding(get: { !familyContext.pendingInvites.isEmpty }, set: { _ in })) {
            InvitationPromptView().environmentObject(familyContext)
        }
        .alert(bindTitle, isPresented: Binding(get: { bindCode != nil }, set: { if !$0 { bindCode = nil } })) {
            Button("取消", role: .cancel) { bindCode = nil }
            Button("绑定") { if let c = bindCode { Task { await bindDevice(c) } } }
        } message: {
            Text("绑定后，这台 iPad 一直显示家里的菜单，直到户主解绑。")
        }
        .task {
            // A link that opened the app before login: an invite goes into the invitation prompt
            // before families load, so no family of my own is created first.
            if links.pending == nil, let later = links.afterLogin { links.pending = later }
            links.afterLogin = nil
            if case .invite(let code) = links.pending {
                links.pending = nil
                do { try await familyContext.offerInvite(code: code) } catch { guestIntentMessage = FAToastState(text: error.faMessage) }
            }
            await familyContext.load()
            if links.pending != nil { await handle(links.pending) }
        }
        .onChange(of: links.pending) { _, link in Task { await handle(link) } }
        .onChange(of: familyContext.families.isEmpty) { _, empty in
            if !empty { Task { await finishGuestIntent() } }
        }
    }

    private var bindTitle: String {
        "把 iPad 绑定到「\(familyContext.current?.name ?? "我的家")」？"
    }

    private func handle(_ link: FADeepLink?) async {
        guard let link else { return }
        links.pending = nil
        switch link {
        case .invite(let code):
            do { try await familyContext.offerInvite(code: code) } catch { guestIntentMessage = FAToastState(text: error.faMessage) }
        case .bindDevice(let code):
            await familyContext.ensureLoaded()
            guard let family = familyContext.current else { return }
            if family.iAmHead { bindCode = code } else { guestIntentMessage = FAToastState(text: "只有户主可以绑定家庭 iPad") }
        }
    }

    private func bindDevice(_ code: String) async {
        bindCode = nil
        guard let family = familyContext.current else { return }
        do {
            let d = try await familyContext.service.bindDevice(family.familyId, pairingCode: code)
            guestIntentMessage = FAToastState(text: "已绑定\(d.deviceName)")
        } catch {
            guestIntentMessage = FAToastState(text: error.faMessage)
        }
    }

    /// A guest tapped 喜欢 or 加菜 before logging in: finish it now on the family menu.
    private func finishGuestIntent() async {
        guard let intent = FAGuestIntent.take() else { return }
        let service = familyContext.service
        let fid = familyContext.current?.familyId
        switch intent.action {
        case .like:
            let week = FACalendar.string(FACalendar.monday(of: FACalendar.date(intent.date) ?? Date()))
            if let menu = try? await service.weekMenu(familyId: fid, weekOf: week),
               let item = menu.day(intent.date)?.meal(intent.meal)?.items.first(where: { $0.dishName == intent.dishName }) {
                _ = try? await service.setLike(item.itemId, liked: true, actingMemberId: nil)
                guestIntentMessage = FAToastState(text: "已记上喜欢：\(intent.dishName)")
            } else {
                guestIntentMessage = FAToastState(text: "菜单已换成你家的，“\(intent.dishName)”不在里面", actionTitle: "加进去") {
                    Task {
                        _ = try? await service.addItem(familyId: fid, date: intent.date, meal: intent.meal, dishName: intent.dishName, actingMemberId: nil)
                        familyContext.menuChanged()
                    }
                }
            }
        case .add:
            if (try? await service.addItem(familyId: fid, date: intent.date, meal: intent.meal, dishName: intent.dishName, actingMemberId: nil)) != nil {
                guestIntentMessage = FAToastState(text: "已加到菜单：\(intent.dishName)")
            }
        }
        familyContext.menuChanged()
    }
}
