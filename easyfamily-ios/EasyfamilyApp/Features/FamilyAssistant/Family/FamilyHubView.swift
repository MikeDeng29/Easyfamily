import SwiftUI

/// 大家庭 (board 7). Feature-neutral: me, members, family name, city and devices. No taste or
/// other feature fields here. Only the head invites, removes and changes family settings.
struct FamilyHubView: View {
    @EnvironmentObject private var context: FamilyContext
    @State private var detail: FAFamilyDetail?
    @State private var invites: [FAInvite] = []
    @State private var deviceCount = 0
    @State private var city: String?
    @State private var showSwitch = false
    @State private var showInvite = false
    @State private var showAddMember = false
    @State private var showTransfer = false
    @State private var renaming = false
    @State private var newName = ""
    @State private var confirmLeave = false
    @State private var removeTarget: FAMember?
    @State private var shareItem: ShareItem?
    @State private var toast: FAToastState?

    private var service: FAService { context.service }
    private var family: FAFamily? { context.current }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                familyCard
                membersSection
                settingsSection
            }
            .padding(20)
        }
        .background(FAColor.background)
        .navigationTitle("大家庭")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showSwitch, onDismiss: { Task { await reload() } }) {
            FamilySwitchView().environmentObject(context)
        }
        .sheet(isPresented: $showInvite, onDismiss: { Task { await reload() } }) {
            if let f = family { InviteView(service: service, family: f) }
        }
        .sheet(isPresented: $showAddMember, onDismiss: { Task { await reload() } }) {
            if let f = family { AddOfflineMemberView(service: service, familyId: f.familyId) }
        }
        .sheet(isPresented: $showTransfer, onDismiss: { Task { await reload() } }) {
            if let d = detail { TransferHeadView(service: service, detail: d) }
        }
        .sheet(item: $shareItem) { item in ShareSheet(items: [item.text, item.url]) }
        .alert("家庭名称", isPresented: $renaming) {
            TextField("1–20 个字", text: $newName)
            Button("取消", role: .cancel) {}
            Button("保存") { Task { await rename() } }
        } message: {
            Text("全家都会看到这个名字")
        }
        .confirmationDialog("退出这个家庭？", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("退出", role: .destructive) { Task { await leave() } }
        } message: {
            Text("你加的菜会保留。退出后不再计入这个家吃饭的人数。")
        }
        .confirmationDialog("移除\(removeTarget?.displayName ?? "")？", isPresented: Binding(get: { removeTarget != nil }, set: { if !$0 { removeTarget = nil } }),
                            titleVisibility: .visible, presenting: removeTarget) { m in
            Button("移除", role: .destructive) { Task { await remove(m) } }
        } message: { _ in
            Text("Ta 加的菜会保留，以后不再计入吃饭人数。")
        }
        .faToast($toast)
        .task { await reload() }
        .refreshable { await reload() }
    }

    private func reload() async {
        await context.load()
        guard let f = family else { return }
        detail = try? await service.familyDetail(f.familyId)
        if f.iAmHead { invites = (try? await service.familyInvites(f.familyId)) ?? [] }
        deviceCount = (try? await service.devices(f.familyId))?.count ?? 0
        city = (try? await service.preferences(f.familyId))?.city
    }

    // MARK: - Sections

    private var familyCard: some View {
        HStack(spacing: 12) {
            Image(systemName: "house.fill").font(.system(size: 20)).foregroundColor(FAColor.accent)
                .frame(width: 48, height: 48).background(FAColor.accentSoft).clipShape(RoundedRectangle(cornerRadius: 14))
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(family?.name ?? "我的家").font(.system(size: 18, weight: .bold)).foregroundColor(FAColor.ink)
                    if family?.isDefault == true { FATag(text: "默认", style: .family) }
                }
                Text(countText).font(.system(size: 13)).foregroundColor(FAColor.ink3)
            }
            Spacer()
            Button("切换") { showSwitch = true }
                .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent)
                .padding(.horizontal, 14).frame(minHeight: 36)
                .overlay(Capsule().stroke(FAColor.border, lineWidth: 1.5))
        }
        .faCard()
    }

    private var countText: String {
        guard let f = family else { return "" }
        return "\(f.memberCount) 位成员" + (f.pendingCount > 0 ? " · \(f.pendingCount) 位待加入" : "")
    }

    private var membersSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: "家人")
            VStack(spacing: 0) {
                let members = detail?.members ?? []
                ForEach(Array(members.enumerated()), id: \.element.id) { i, m in
                    memberRow(m)
                    if i < members.count - 1 { Divider().overlay(FAColor.divider).padding(.leading, 50) }
                }
                if detail == nil { ProgressView().padding() }
            }
            .faCard(padding: 12)
            if family?.iAmHead == true {
                HStack(spacing: 10) {
                    Button("邀请家人") { showInvite = true }.buttonStyle(FAPrimaryButtonStyle())
                    Button("添加不用 App 的家人") { showAddMember = true }.buttonStyle(FASecondaryButtonStyle())
                }
            }
        }
    }

    private func memberRow(_ m: FAMember) -> some View {
        HStack(spacing: 12) {
            FAAvatar(text: m.avatar, size: 38, filled: m.isMe)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(m.displayName + (m.isMe ? "（我）" : "")).font(.system(size: 15, weight: .semibold)).foregroundColor(FAColor.ink)
                    if m.isHead { FATag(text: "户主", style: .reason) }
                    if m.status == .pending { FATag(text: "待加入", style: .added) }
                }
                if let sub = subtitle(m) { Text(sub).font(.system(size: 12)).foregroundColor(FAColor.ink3) }
            }
            Spacer()
            if m.status == .pending && family?.iAmHead == true {
                Button("再发一次") { Task { await resend(m) } }
                    .font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.accent).frame(minHeight: 36)
            } else if family?.iAmHead == true && !m.isHead && !m.isMe {
                Menu {
                    Button("移除", role: .destructive) { removeTarget = m }
                } label: {
                    Image(systemName: "ellipsis").foregroundColor(FAColor.ink3).frame(width: 36, height: 36)
                }
                .accessibilityLabel("\(m.displayName)的更多操作")
            }
        }
        .frame(minHeight: 52)
    }

    private func subtitle(_ m: FAMember) -> String? {
        if m.status == .pending {
            let inv = invites.first { $0.memberId == m.memberId }
            let hours = inv.flatMap { FACalendar.parseLocal($0.expiresAt) }.map { max(0, Int($0.timeIntervalSince(FACalendar.now()) / 3600)) }
            return "等 Ta 在微信里点“确认加入”" + (hours.map { " · \($0) 小时后失效" } ?? "")
        }
        var parts: [String] = []
        if !m.hasApp { parts.append("不用 App") }
        if let a = m.ageBand, a != .adult { parts.append(a.label) }
        if let p = m.phoneMasked, m.isMe || family?.iAmHead == true { parts.append(p) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private var settingsSection: some View {
        VStack(spacing: 0) {
            settingRow("家庭名称", value: family?.name ?? "", enabled: family?.iAmHead == true) {
                newName = family?.name ?? ""
                renaming = true
            }
            Divider().overlay(FAColor.divider)
            NavigationLink {
                PreferencesView(service: service, familyId: family?.familyId ?? "")
            } label: {
                settingLabel("家庭城市", value: (city ?? "—") + " · 户主设置")
            }
            .buttonStyle(.plain)
            Divider().overlay(FAColor.divider)
            NavigationLink {
                DevicesView(service: service, family: family)
            } label: {
                settingLabel("家庭设备", value: deviceCount == 0 ? "还没有" : "iPad \(deviceCount) 台")
            }
            .buttonStyle(.plain)
            Divider().overlay(FAColor.divider)
            if family?.iAmHead == true {
                settingRow("转让户主", value: "", enabled: true) { showTransfer = true }
            } else {
                Button { confirmLeave = true } label: {
                    HStack { Text("退出这个家庭").foregroundColor(AppPalette.error); Spacer() }.frame(minHeight: 48)
                }
            }
        }
        .padding(.horizontal, 14)
        .background(Color.white)
        .clipShape(RoundedRectangle(cornerRadius: 16))
    }

    private func settingRow(_ title: String, value: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) { settingLabel(title, value: value, chevron: enabled) }
            .buttonStyle(.plain)
            .disabled(!enabled)
    }

    private func settingLabel(_ title: String, value: String, chevron: Bool = true) -> some View {
        HStack {
            Text(title).font(.system(size: 15)).foregroundColor(FAColor.ink)
            Spacer()
            Text(value).font(.system(size: 14)).foregroundColor(FAColor.ink3)
            if chevron { Image(systemName: "chevron.right").font(.system(size: 12, weight: .semibold)).foregroundColor(FAColor.ink3) }
        }
        .frame(minHeight: 48)
        .contentShape(Rectangle())
    }

    // MARK: - Actions

    private func resend(_ m: FAMember) async {
        guard let f = family else { return }
        do {
            let inv = try await service.resendInvite(f.familyId, memberId: m.memberId)
            if let s = inv.inviteUrl, let url = URL(string: s) {
                shareItem = ShareItem(text: InviteView.message(inviter: inv.inviterName, family: inv.familyName, as: inv.displayName), url: url)
            }
            await reload()
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func rename() async {
        guard let f = family else { return }
        do {
            _ = try await service.renameFamily(f.familyId, name: newName)
            await reload()
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func leave() async {
        guard let f = family else { return }
        do {
            try await service.leaveFamily(f.familyId)
            await reload()
            context.menuChanged()
            toast = FAToastState(text: "已退出「\(f.name)」")
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func remove(_ m: FAMember) async {
        guard let f = family else { return }
        do {
            try await service.removeMember(f.familyId, memberId: m.memberId)
            await reload()
            context.menuChanged()
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }
}

// MARK: - Transfer head

struct TransferHeadView: View {
    let service: FAService
    let detail: FAFamilyDetail
    @Environment(\.dismiss) private var dismiss
    @State private var target: FAMember?
    @State private var error: String?

    private var candidates: [FAMember] { detail.members.filter { !$0.isMe && $0.status == .active && $0.hasApp } }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(candidates) { m in
                        Button { target = m } label: {
                            HStack {
                                FAAvatar(text: m.avatar, size: 32)
                                Text(m.displayName).foregroundColor(FAColor.ink)
                                Spacer()
                                if target == m { Image(systemName: "checkmark").foregroundColor(FAColor.accent) }
                            }
                        }
                    }
                } footer: {
                    Text(candidates.isEmpty ? "只能转给已加入、用 App 的家人。先邀请家人加入。" : "转让后你变成普通成员，家里的 iPad 绑定不受影响。")
                }
                if let error { Text(error).foregroundColor(AppPalette.error) }
            }
            .navigationTitle("转让户主")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("转让") {
                        Task {
                            guard let t = target else { return }
                            do {
                                try await service.transferHead(detail.familyId, to: t.memberId)
                                dismiss()
                            } catch { self.error = error.faMessage }
                        }
                    }
                    .disabled(target == nil)
                }
            }
        }
    }
}

// MARK: - Share sheet

struct ShareItem: Identifiable {
    let id = UUID()
    let text: String
    let url: URL
}

/// System share sheet; WeChat shows up here when installed.
struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }
    func updateUIViewController(_ vc: UIActivityViewController, context: Context) {}
}
