import SwiftUI

struct MainTabView: View {
    @State private var selectedTab: Int = 0
    @StateObject private var familyContext: FamilyContext
    @State private var guestIntentMessage: FAToastState?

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
        .task { await familyContext.load() }
        .onChange(of: familyContext.families.isEmpty) { _, empty in
            if !empty { Task { await finishGuestIntent() } }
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
