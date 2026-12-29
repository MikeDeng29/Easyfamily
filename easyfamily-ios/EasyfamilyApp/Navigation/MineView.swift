import SwiftUI

struct MineView: View {
    @EnvironmentObject private var session: AuthSession
    @EnvironmentObject private var familyContext: FamilyContext
    @AppStorage(FADeviceStore.personalKey) private var personalIPad = false
    @State private var showLogoutConfirm = false
    @State private var showFeedback = false
    @State private var showProfileEdit = false
    @State private var showSetPassword = false
    @State private var phoneCount: Int?
    @State private var familyCount: Int?
    @State private var financeRole: String = "none"
    @State private var userProfile: UserProfile? = nil

    private struct Destination: Identifiable {
        let id: String
        let title: String
        let icon: String
        let color: Color
        let background: Color
    }

    private var visibleDestinations: [Destination] {
        var list: [Destination] = [
            Destination(id: "family", title: "大家庭", icon: "house.fill", color: AppPalette.coral, background: AppPalette.softCoral),
            Destination(id: "phone", title: "手机号", icon: "phone.fill", color: AppPalette.violet, background: AppPalette.softViolet),
            Destination(id: "vehicle", title: "车辆", icon: "car.fill", color: AppPalette.amber, background: AppPalette.softAmber),
            Destination(id: "bill", title: "账单", icon: "yensign.circle.fill", color: AppPalette.violet, background: AppPalette.softViolet),
            Destination(id: "weekly_menu", title: "每周菜单", icon: "leaf.fill", color: Color(hex: 0x2E7D32), background: Color(hex: 0xE8F5E9)),
            Destination(id: "diet", title: "我的忌口和过敏", icon: "exclamationmark.shield.fill", color: AppPalette.amber, background: AppPalette.softAmber),
        ]
        // 自己的财务始终可用，与家庭角色无关
        list.append(contentsOf: [
            Destination(id: "finance", title: "财务健康", icon: "chart.xyaxis.line", color: AppPalette.violet, background: AppPalette.softViolet),
            Destination(id: "assets", title: "家庭资产", icon: "chart.pie.fill", color: Color(hex: 0x2E7D32), background: Color(hex: 0xE8F5E9)),
            Destination(id: "liabilities", title: "家庭负债", icon: "creditcard.fill", color: AppPalette.coral, background: AppPalette.softCoral),
        ])
        if financeRole == "head" {
            list.append(Destination(id: "finance_permissions", title: "财务授权", icon: "person.badge.key.fill", color: AppPalette.violet, background: AppPalette.softViolet))
        }
        return list
    }

    private let feedbackDestination = Destination(id: "feedback", title: "问题反馈", icon: "exclamationmark.bubble.fill", color: AppPalette.coral, background: AppPalette.softCoral)

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 24) {
                    profileCard

                    VStack(spacing: 0) {
                        ForEach(visibleDestinations) { destination in
                            NavigationLink(value: destination.id) {
                                row(for: destination)
                            }
                            Divider().padding(.leading, 60)
                        }
                        Button {
                            showFeedback = true
                        } label: {
                            row(for: feedbackDestination)
                        }
                        Divider().padding(.leading, 60)
                        Button {
                            showSetPassword = true
                        } label: {
                            passwordRow
                        }
                    }
                    .background(AppPalette.surface)
                    .cornerRadius(16)
                    .padding(.horizontal, 16)

                    if UIDevice.current.userInterfaceIdiom == .pad {
                        Button("把这台 iPad 设为家庭菜单屏") { personalIPad = false }
                            .buttonStyle(FASecondaryButtonStyle())
                            .padding(.horizontal, 16)
                            .padding(.top, 16)
                    }

                    Button("退出登录") {
                        showLogoutConfirm = true
                    }
                    .font(.subheadline)
                    .foregroundColor(AppPalette.error)
                    .padding(.top, 16)

                    Spacer(minLength: 40)
                }
                .padding(.top, 8)
            }
            .background(AppPalette.background)
            .navigationTitle("我的")
            .sheet(isPresented: $showFeedback) {
                FeedbackView()
                    .environmentObject(session)
            }
            .navigationDestination(for: String.self) { id in
                switch id {
                case "family": FamilyHubView()
                case "phone": PhoneView()
                case "query": QueryView()
                case "vehicle": VehicleListView()
                case "bill": BillListView()
                case "finance": FinancialHealthView()
                case "assets": AssetListView()
                case "liabilities": LiabilityListView()
                case "finance_permissions": FinancePermissionView()
                case "weekly_menu": FamilyMenuView(service: familyContext.service, familyId: familyContext.current?.familyId)
                case "diet": MyDietView(service: familyContext.service)
                default: EmptyView()
                }
            }
            .confirmationDialog("确定要退出登录吗？", isPresented: $showLogoutConfirm, titleVisibility: .visible) {
                Button("退出登录", role: .destructive) { session.logout() }
                Button("取消", role: .cancel) {}
            }
            .task {
                guard let token = session.accessToken else { return }
                async let phones = try? APIService.listMyPhones(token: token)
                async let family = try? APIService.listFamilyMembers(token: token)
                async let roleResult = try? APIService.getFinanceRole(token: token)
                async let profile = try? APIService.getUserProfile(token: token)
                phoneCount = await phones?.count
                familyCount = await family?.count
                financeRole = await roleResult?.role ?? "none"
                userProfile = await profile
            }
            .sheet(isPresented: $showProfileEdit) {
                ProfileEditView(profile: userProfile) { updated in
                    userProfile = updated
                }
                .environmentObject(session)
            }
            .sheet(isPresented: $showSetPassword) {
                if let token = session.accessToken {
                    SetPasswordView(
                        hasPassword: userProfile?.hasPassword == true,
                        token: token,
                        onSuccess: {
                            userProfile = UserProfile(
                                userId: userProfile?.userId ?? "",
                                phone: userProfile?.phone,
                                nickname: userProfile?.nickname,
                                butlerName: userProfile?.butlerName,
                                butlerAvatarId: userProfile?.butlerAvatarId,
                                butlerPersona: userProfile?.butlerPersona,
                                email: userProfile?.email,
                                hasPassword: true,
                                city: userProfile?.city
                            )
                        }
                    )
                }
            }
        }
    }

    private var profileCard: some View {
        Button { showProfileEdit = true } label: {
            HStack(spacing: 14) {
                let avatarId = userProfile?.butlerAvatarId ?? 1
                Image(systemName: ButlerAvatar.icon(for: avatarId))
                    .font(.system(size: 26, weight: .semibold))
                    .foregroundColor(.white)
                    .frame(width: 56, height: 56)
                    .background(ButlerAvatar.color(for: avatarId))
                    .clipShape(Circle())

                VStack(alignment: .leading, spacing: 6) {
                    Text(userProfile?.nickname ?? "青鸟管家用户")
                        .font(.headline)
                        .foregroundColor(AppPalette.textPrimary)

                    if let phone = userProfile?.phone {
                        Label(phone, systemImage: "phone.fill")
                            .font(.caption)
                            .foregroundColor(AppPalette.textSecondary)
                    }

                    if let email = userProfile?.email, !email.isEmpty {
                        Label(email, systemImage: "envelope.fill")
                            .font(.caption)
                            .foregroundColor(AppPalette.textSecondary)
                    }

                    if let phoneCount, let familyCount {
                        Text("已绑定 \(phoneCount) 个手机号 · 家庭成员 \(familyCount) 人")
                            .font(.caption2)
                            .foregroundColor(AppPalette.textSecondary.opacity(0.7))
                    }
                }

                Spacer()

                Image(systemName: "chevron.right")
                    .font(.caption)
                    .foregroundColor(AppPalette.textSecondary)
            }
            .padding(16)
            .background(AppPalette.surface)
            .cornerRadius(16)
            .padding(.horizontal, 16)
        }
        .buttonStyle(.plain)
    }

    private var passwordRow: some View {
        HStack(spacing: 14) {
            Image(systemName: "lock.fill")
                .font(.system(size: 16, weight: .medium))
                .foregroundColor(AppPalette.violet)
                .frame(width: 32, height: 32)
                .background(AppPalette.softViolet)
                .clipShape(RoundedRectangle(cornerRadius: 8))

            Text(userProfile?.hasPassword == true ? "修改登录密码" : "设置登录密码")
                .foregroundColor(AppPalette.textPrimary)

            Spacer()

            if userProfile?.hasPassword == true {
                Text("已设置")
                    .font(.caption)
                    .foregroundColor(AppPalette.textSecondary)
                    .padding(.trailing, 4)
            }

            Image(systemName: "chevron.right")
                .font(.caption)
                .foregroundColor(AppPalette.textSecondary)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .contentShape(Rectangle())
    }

    private func row(for destination: Destination) -> some View {
        HStack(spacing: 14) {
            Image(systemName: destination.icon)
                .font(.system(size: 16, weight: .medium))
                .foregroundColor(destination.color)
                .frame(width: 32, height: 32)
                .background(destination.background)
                .clipShape(RoundedRectangle(cornerRadius: 8))

            Text(destination.title)
                .foregroundColor(AppPalette.textPrimary)

            Spacer()

            Image(systemName: "chevron.right")
                .font(.caption)
                .foregroundColor(AppPalette.textSecondary)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .contentShape(Rectangle())
    }
}
