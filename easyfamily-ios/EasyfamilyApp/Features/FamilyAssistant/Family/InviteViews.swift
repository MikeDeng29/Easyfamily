import SwiftUI

/// 邀请家人 (board 8): pick what the family calls them, preview the WeChat card, send the link
/// through the share sheet. They join only after tapping 确认加入; links last 24 hours, single use.
struct InviteView: View {
    let service: FAService
    let family: FAFamily

    @Environment(\.dismiss) private var dismiss
    @State private var relation = "奶奶"
    @State private var custom = ""
    @State private var showAddOffline = false
    @State private var shareItem: ShareItem?
    @State private var sending = false
    @State private var error: String?

    private static let options: [(String, Relation)] = [("爸爸", .parent), ("妈妈", .parent), ("爷爷", .grandparent), ("奶奶", .grandparent),
                                                        ("外公", .grandparent), ("外婆", .grandparent), ("自己填", .other)]

    private var name: String {
        relation == "自己填" ? custom.trimmingCharacters(in: .whitespaces) : relation
    }

    static func message(inviter: String, family: String, as name: String) -> String {
        "\(inviter) 邀请你加入「\(family)」。加入后你是“\(name)”，可以一起看每周菜单、加想吃的菜。点链接，在 easyFamily 里点“确认加入”。"
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    VStack(alignment: .leading, spacing: 8) {
                        FASectionTitle(text: "在家里怎么称呼 Ta")
                        FAChipGrid(items: Self.options.map(\.0), isOn: { $0 == relation }, toggle: { relation = $0 }, minWidth: 70)
                        if relation == "自己填" {
                            TextField("比如：小姨", text: $custom)
                                .padding(.horizontal, 12).frame(minHeight: 44)
                                .background(Color.white)
                                .overlay(RoundedRectangle(cornerRadius: 12).stroke(FAColor.border, lineWidth: 1.5))
                                .clipShape(RoundedRectangle(cornerRadius: 12))
                        }
                        Text("称呼全家通用，家人看到的都是“\(name.isEmpty ? "…" : name)”。").font(.system(size: 12)).foregroundColor(FAColor.ink3)
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        FASectionTitle(text: "Ta 在微信里会看到")
                        VStack(alignment: .leading, spacing: 8) {
                            Text("\(family.headName) 邀请你加入「\(family.name)」").font(.system(size: 15, weight: .bold)).foregroundColor(FAColor.ink)
                            Text("加入后你是“\(name.isEmpty ? "…" : name)”，可以一起看每周菜单、加想吃的菜。").font(.system(size: 13)).foregroundColor(FAColor.ink2)
                            Text("确认加入").font(.system(size: 14, weight: .bold)).foregroundColor(.white)
                                .frame(maxWidth: .infinity, minHeight: 40).background(Color(hex: 0x07C160)).clipShape(RoundedRectangle(cornerRadius: 8))
                        }
                        .padding(14)
                        .background(Color(hex: 0xF5F5F5))
                        .clipShape(RoundedRectangle(cornerRadius: 14))
                        .accessibilityElement(children: .combine)
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        rule("Ta 点了“确认加入”才算加入，之前显示“待加入”。")
                        rule("链接 24 小时内有效，只能用一次。")
                        rule("暂时不核对手机号，请只发给家人。")
                    }
                    if let error { Text(error).font(.system(size: 13)).foregroundColor(AppPalette.error) }
                }
                .padding(20)
            }
            .background(FAColor.background)
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 8) {
                    Button(sending ? "正在生成链接…" : "发到微信") { Task { await send() } }
                        .buttonStyle(FAPrimaryButtonStyle(enabled: !name.isEmpty && !sending))
                        .disabled(name.isEmpty || sending)
                    Button("家人不用 App？直接添加") { showAddOffline = true }
                        .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent).frame(minHeight: 40)
                }
                .padding(.horizontal, 20).padding(.vertical, 8)
                .background(FAColor.background)
            }
            .navigationTitle("邀请家人")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
            .sheet(item: $shareItem, onDismiss: { dismiss() }) { item in ShareSheet(items: [item.text, item.url]) }
            .sheet(isPresented: $showAddOffline) { AddOfflineMemberView(service: service, familyId: family.familyId, initialName: name) }
        }
    }

    private func rule(_ text: String) -> some View {
        HStack(alignment: .top, spacing: 6) {
            Text("•").foregroundColor(FAColor.ink3)
            Text(text).font(.system(size: 13)).foregroundColor(FAColor.ink2)
        }
    }

    private func send() async {
        sending = true
        error = nil
        defer { sending = false }
        let rel = Self.options.first { $0.0 == relation }?.1 ?? .other
        do {
            let inv = try await service.createInvite(family.familyId, displayName: name, relation: rel)
            guard let s = inv.inviteUrl, let url = URL(string: s) else { throw FAError.code("EMPTY", "没拿到邀请链接") }
            shareItem = ShareItem(text: Self.message(inviter: inv.inviterName, family: inv.familyName, as: inv.displayName), url: url)
        } catch {
            self.error = error.faMessage
        }
    }
}

/// 添加不用 App 的家人 (board 8b): only a 称呼 and an age band, so meals count them. Children
/// under 18 can only be added by a parent.
struct AddOfflineMemberView: View {
    let service: FAService
    let familyId: String
    var initialName = ""

    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var age: AgeBand = .child
    @State private var isParent = false
    @State private var saving = false
    @State private var error: String?

    private var canSave: Bool {
        let n = name.trimmingCharacters(in: .whitespaces)
        return !n.isEmpty && n.count <= 10 && (!age.isMinor || isParent) && !saving
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    Text("比如孩子、不用手机的老人。加进来以后，排菜单时会算上 Ta 吃饭。")
                        .font(.system(size: 14)).foregroundColor(FAColor.ink2)
                    VStack(alignment: .leading, spacing: 6) {
                        Text("称呼").font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.ink2)
                        TextField("比如：小朋友", text: $name)
                            .font(.system(size: 17))
                            .padding(.horizontal, 14).frame(minHeight: 50)
                            .background(Color.white)
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(FAColor.border, lineWidth: 1.5))
                            .clipShape(RoundedRectangle(cornerRadius: 14))
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        FASectionTitle(text: "年龄段")
                        FAChipGrid(items: AgeBand.allCases.map(\.label), isOn: { $0 == age.label },
                                   toggle: { l in age = AgeBand.allCases.first { $0.label == l } ?? .adult }, minWidth: 80)
                        Text("用来估分量，比如孩子和老人吃得少、要软一点。").font(.system(size: 12)).foregroundColor(FAColor.ink3)
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        Text("只存称呼和年龄段").font(.system(size: 14, weight: .bold)).foregroundColor(FAColor.ink)
                        Text("不存姓名、生日、照片和手机号。未满 18 岁的孩子，只能由父母添加。")
                            .font(.system(size: 13)).foregroundColor(FAColor.ink2)
                        if age.isMinor {
                            Toggle(isOn: $isParent) {
                                Text("我是 Ta 的父母").font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.ink)
                            }
                            .tint(FAColor.accent)
                        }
                    }
                    .padding(14)
                    .background(FAColor.track)
                    .clipShape(RoundedRectangle(cornerRadius: 14))
                    if let error { Text(error).font(.system(size: 13)).foregroundColor(AppPalette.error) }
                }
                .padding(20)
            }
            .background(FAColor.background)
            .safeAreaInset(edge: .bottom) {
                Button(saving ? "正在添加…" : "添加") { Task { await save() } }
                    .buttonStyle(FAPrimaryButtonStyle(enabled: canSave))
                    .disabled(!canSave)
                    .padding(.horizontal, 20).padding(.vertical, 10)
                    .background(FAColor.background)
            }
            .navigationTitle("添加不用 App 的家人")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
            .onAppear { if name.isEmpty { name = initialName } }
        }
    }

    private func save() async {
        saving = true
        defer { saving = false }
        do {
            _ = try await service.addOfflineMember(familyId, displayName: name.trimmingCharacters(in: .whitespaces),
                                                   relation: age.isMinor ? .child : nil, ageBand: age, guardianConsent: isParent)
            dismiss()
        } catch {
            self.error = error.faMessage
        }
    }
}

/// 切换默认家庭 (board 9): tap to switch, every feature then shows that family. Invitations
/// sent to my phone number show here with 接受 / 拒绝.
struct FamilySwitchView: View {
    @EnvironmentObject private var context: FamilyContext
    @Environment(\.dismiss) private var dismiss
    @State private var invites: [FAInvite] = []
    @State private var creating = false
    @State private var newName = ""
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(context.families) { f in
                        Button {
                            Task {
                                do { try await context.setDefault(f.familyId); dismiss() } catch { self.error = error.faMessage }
                            }
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(f.name).font(.system(size: 16, weight: .bold)).foregroundColor(FAColor.ink)
                                    Text("\(f.iAmHead ? "我是户主" : "户主：\(f.headName)") · \(f.memberCount) 位成员")
                                        .font(.system(size: 12)).foregroundColor(FAColor.ink3)
                                }
                                Spacer()
                                Image(systemName: f.isDefault ? "largecircle.fill.circle" : "circle")
                                    .font(.system(size: 20)).foregroundColor(f.isDefault ? FAColor.accent : FAColor.border)
                            }
                            .frame(minHeight: 48)
                        }
                        .accessibilityAddTraits(f.isDefault ? [.isSelected] : [])
                    }
                } header: {
                    Text("点一下就切换，菜单等各项功能马上看这个家。")
                }

                if !invites.isEmpty {
                    Section("邀请") {
                        ForEach(invites) { inv in
                            VStack(alignment: .leading, spacing: 8) {
                                Text("邀请你加入「\(inv.familyName)」").font(.system(size: 15, weight: .bold)).foregroundColor(FAColor.ink)
                                Text(inviteSubtitle(inv)).font(.system(size: 12)).foregroundColor(FAColor.ink3)
                                HStack(spacing: 10) {
                                    Button("拒绝") { Task { await respond(inv, accept: false) } }.buttonStyle(FASecondaryButtonStyle())
                                    Button("接受") { Task { await respond(inv, accept: true) } }.buttonStyle(FAPrimaryButtonStyle())
                                }
                            }
                            .padding(.vertical, 6)
                        }
                    }
                }

                Section {
                    Button("+ 新建家庭") { newName = ""; creating = true }.foregroundColor(FAColor.accent)
                }
                if let error { Text(error).foregroundColor(AppPalette.error) }
            }
            .navigationTitle("切换默认家庭")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
            .alert("新建家庭", isPresented: $creating) {
                TextField("比如：爸妈家", text: $newName)
                Button("取消", role: .cancel) {}
                Button("新建") { Task { await create() } }
            } message: {
                Text("你是新家庭的户主")
            }
            .task {
                await context.load()
                invites = (try? await context.service.myInvites()) ?? []
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func inviteSubtitle(_ inv: FAInvite) -> String {
        var parts = ["邀请人：\(inv.inviterName)"]
        if let p = inv.phoneMasked { parts.append(p) }
        if let d = FACalendar.parseLocal(inv.expiresAt) {
            parts.append("\(max(0, Int(d.timeIntervalSince(FACalendar.now()) / 3600))) 小时后失效")
        }
        return parts.joined(separator: " · ")
    }

    private func respond(_ inv: FAInvite, accept: Bool) async {
        do {
            if accept { _ = try await context.service.acceptInvite(code: inv.code, setDefault: false) }
            else { try await context.service.declineInvite(code: inv.code) }
            invites.removeAll { $0.code == inv.code }
            await context.load()
        } catch {
            self.error = error.faMessage
        }
    }

    private func create() async {
        do {
            _ = try await context.service.createFamily(name: newName)
            await context.load()
        } catch {
            self.error = error.faMessage
        }
    }
}

/// 家庭设备: shared iPads bound to this family. The iPad shows a 6-digit code (and a QR code
/// with the same code); the head types it here.
struct DevicesView: View {
    let service: FAService
    let family: FAFamily?

    @State private var devices: [FADevice] = []
    @State private var code = ""
    @State private var binding = false
    @State private var unbindTarget: FADevice?
    @State private var toast: FAToastState?
    @State private var scanning = false
    @State private var pinTarget: FADevice?

    var body: some View {
        List {
            Section {
                if devices.isEmpty { Text("还没有绑定设备").foregroundColor(FAColor.ink3) }
                ForEach(devices) { d in
                    HStack {
                        Image(systemName: "ipad.landscape").foregroundColor(FAColor.accent)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(d.deviceName).foregroundColor(FAColor.ink)
                            Text(deviceSubtitle(d)).font(.system(size: 12)).foregroundColor(FAColor.ink3)
                        }
                        Spacer()
                        if family?.iAmHead == true {
                            // Borderless, or a tap anywhere in the row would press both.
                            Button("家庭数据") { pinTarget = d }.buttonStyle(.borderless).foregroundColor(FAColor.accent)
                            Button("解绑") { unbindTarget = d }.buttonStyle(.borderless).foregroundColor(AppPalette.error)
                        }
                    }
                }
            } footer: {
                Text("iPad 绑定的是家庭，换户主后仍有效，户主解绑后立即失效。iPad 上默认只能看菜单、点喜欢、加菜；点“家庭数据”设置密码后，还能凭密码查看你的账单、资产和车辆。")
            }

            if family?.iAmHead == true {
                Section {
                    if PairingScannerView.isAvailable {
                        Button { scanning = true } label: {
                            Label("扫 iPad 上的二维码", systemImage: "qrcode.viewfinder")
                        }
                        .disabled(binding)
                    }
                    TextField("或者填 iPad 上显示的 6 位数字", text: $code)
                        .keyboardType(.numberPad)
                        .font(.system(size: 20, weight: .semibold).monospacedDigit())
                    Button(binding ? "正在绑定…" : "绑定") { Task { await bind() } }
                        .disabled(code.filter(\.isNumber).count != 6 || binding)
                } header: {
                    Text("添加家庭设备")
                } footer: {
                    Text("在 iPad 上打开 easyFamily，点“设为家庭共享设备”，扫屏幕上的二维码，或者把 6 位数字填在这里。")
                }
            }
        }
        .navigationTitle("家庭设备")
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("解绑\(unbindTarget?.deviceName ?? "")？", isPresented: Binding(get: { unbindTarget != nil }, set: { if !$0 { unbindTarget = nil } }),
                            titleVisibility: .visible, presenting: unbindTarget) { d in
            Button("解绑", role: .destructive) { Task { await unbind(d) } }
        } message: { _ in Text("解绑后这台 iPad 马上看不到家庭菜单。") }
        .faToast($toast)
        .sheet(item: $pinTarget) { d in
            DevicePinSheet(service: service, familyId: family?.familyId ?? "", device: d) { message in
                toast = FAToastState(text: message)
                Task { await load() }
            }
        }
        .fullScreenCover(isPresented: $scanning) {
            PairingScannerView { scanned in
                code = scanned
                Task { await bind() }
            }
        }
        .task { await load() }
    }

    private func deviceSubtitle(_ d: FADevice) -> String {
        var parts: [String] = []
        if let by = d.boundByName { parts.append("\(by)绑定") }
        if let at = FACalendar.parseLocal(d.boundAt) { parts.append(FACalendar.shortTimestamp(at)) }
        if d.dataEnabled == true { parts.append("可查看家庭数据") }
        return parts.joined(separator: " · ")
    }

    private func load() async {
        guard let f = family else { return }
        devices = (try? await service.devices(f.familyId)) ?? []
    }

    private func bind() async {
        guard let f = family else { return }
        binding = true
        defer { binding = false }
        do {
            let d = try await service.bindDevice(f.familyId, pairingCode: code.filter(\.isNumber))
            code = ""
            await load()
            toast = FAToastState(text: "已绑定\(d.deviceName)")
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func unbind(_ d: FADevice) async {
        guard let f = family else { return }
        do {
            try await service.unbindDevice(f.familyId, deviceId: d.deviceId)
            await load()
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }
}

/// Head only: set, change or remove the PIN that lets one iPad show my bills, assets and vehicles.
private struct DevicePinSheet: View {
    let service: FAService
    let familyId: String
    let device: FADevice
    let onDone: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var pin = ""
    @State private var again = ""
    @State private var saving = false
    @State private var error: String?

    private var isOn: Bool { device.dataEnabled == true }
    private var valid: Bool { pin.count == 6 && pin.allSatisfy { ("0"..."9").contains($0) } && pin == again }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    SecureField("6 位数字密码", text: $pin).keyboardType(.numberPad)
                    SecureField("再输一次", text: $again).keyboardType(.numberPad)
                    if pin.count == 6, again.count == 6, pin != again {
                        Text("两次输入的密码不一样").font(.system(size: 14)).foregroundColor(AppPalette.error)
                    }
                    if let error { Text(error).font(.system(size: 14)).foregroundColor(AppPalette.error) }
                    Button(isOn ? "更换密码" : "打开家庭数据") {
                        Task { await run(isOn ? "密码已更换" : "已打开家庭数据") {
                            try await service.setDevicePin(familyId, deviceId: device.deviceId, pin: pin)
                        } }
                    }
                    .disabled(!valid || saving)
                } footer: {
                    Text("知道密码的人能在这台 iPad 上看到你的账单、资产、负债和车辆，以及每位家人的收支合计。只能看，不能改。连续输错 5 次会锁 15 分钟；换户主后要重新设置。")
                }
                if isOn {
                    Section {
                        Button("关闭家庭数据", role: .destructive) {
                            Task { await run("已关闭，iPad 上只显示菜单") {
                                try await service.removeDevicePin(familyId, deviceId: device.deviceId)
                            } }
                        }
                        .disabled(saving)
                    }
                }
            }
            .navigationTitle(device.deviceName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
            }
        }
    }

    private func run(_ message: String, _ action: () async throws -> Void) async {
        saving = true
        defer { saving = false }
        do {
            try await action()
            onDone(message)
            dismiss()
        } catch {
            self.error = error.faMessage
        }
    }
}
