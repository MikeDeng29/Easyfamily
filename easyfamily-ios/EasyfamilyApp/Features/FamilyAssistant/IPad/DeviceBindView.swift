import SwiftUI
import CoreImage.CIFilterBuiltins

/// First screen on a new iPad: connect it to the family once; after that it opens straight on the
/// weekly menu. Two ways:
/// - a 6-digit code (and QR code with the same code) that the head enters on their phone
///   (大家庭 → 家庭设备), so no account is ever signed in here;
/// - when the head is already signed in on this iPad, one tap. The personal account is then
///   signed out, because the whole family uses this iPad.
struct DeviceBindView: View {
    let session: AuthSession
    let usePersonally: () -> Void

    @State private var pairing: FAPairing?
    @State private var error: String?
    @State private var secondsLeft = 0
    @State private var myFamilies: [FAFamily] = []
    @State private var connecting: String?

    private let service = FAServices.forGuest()

    var body: some View {
        GeometryReader { geo in
            ScrollView {
                VStack(spacing: 32) {
                    VStack(spacing: 10) {
                        Text("把这台 iPad 设为家庭菜单屏").font(.system(size: 34, weight: .bold)).foregroundColor(FAColor.ink)
                        Text("只需设置一次。以后打开就是家里的每周菜单，不用登录。")
                            .font(.system(size: 18)).foregroundColor(FAColor.ink2)
                    }
                    .multilineTextAlignment(.center)
                    if !myFamilies.isEmpty { oneTap }
                    codeCard
                    if let error { Text(error).font(.system(size: 16)).foregroundColor(AppPalette.error) }
                    Text("账单、资产和车辆默认不显示，户主在手机上设了密码后，输入密码才能看。")
                        .font(.system(size: 15)).foregroundColor(FAColor.ink3).multilineTextAlignment(.center)
                    Button("这是我自己的 iPad，按个人方式使用", action: usePersonally)
                        .font(.system(size: 16, weight: .semibold)).foregroundColor(FAColor.accent).frame(minHeight: 44)
                    if FAServices.useMock {
                        Button("演示：直接绑定到示例家庭") { finish(FAMockService.shared.demoPairingStatus()) }
                            .font(.system(size: 14)).foregroundColor(FAColor.ink3)
                    }
                }
                .padding(32)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity, minHeight: geo.size.height)
            }
        }
        .background(FAColor.background.ignoresSafeArea())
        .task { await start() }
        .task { await loadMyFamilies() }
        .task(id: pairing?.pairingCode) { await poll() }
    }

    /// Signed in as the head on this iPad: no phone needed.
    private var oneTap: some View {
        VStack(spacing: 12) {
            ForEach(myFamilies) { family in
                Button(connecting == family.familyId ? "正在设置…" : "显示「\(family.name)」的菜单") {
                    Task { await connect(family) }
                }
                .buttonStyle(FAPrimaryButtonStyle(enabled: pairing != nil && connecting == nil))
                .disabled(pairing == nil || connecting != nil)
            }
            Text("设好后，这台 iPad 会退出你的个人账号。").font(.system(size: 15)).foregroundColor(FAColor.ink2)
        }
        .frame(maxWidth: 440)
    }

    private var codeCard: some View {
        VStack(spacing: 20) {
            Text(myFamilies.isEmpty ? "户主在手机上打开 easyFamily → 大家庭 → 家庭设备，输入这 6 位数字"
                 : "或者让户主在手机上打开 easyFamily → 大家庭 → 家庭设备，输入这 6 位数字")
                .font(.system(size: 17)).foregroundColor(FAColor.ink).multilineTextAlignment(.center)
            if let p = pairing {
                HStack(spacing: 32) {
                    if let img = qrImage(p.qrPayload) {
                        Image(uiImage: img).interpolation(.none).resizable().frame(width: 150, height: 150)
                            .accessibilityLabel("绑定二维码")
                    }
                    VStack(alignment: .leading, spacing: 8) {
                        Text(spaced(p.pairingCode))
                            .font(.system(size: 56, weight: .bold, design: .rounded).monospacedDigit())
                            .foregroundColor(FAColor.ink).lineLimit(1).minimumScaleFactor(0.6)
                            .accessibilityLabel("绑定码 \(p.pairingCode.map(String.init).joined(separator: " "))")
                        Text(secondsLeft > 0 ? "\(secondsLeft / 60):\(String(format: "%02d", secondsLeft % 60)) 后自动换新" : "正在换新的绑定码…")
                            .font(.system(size: 15)).monospacedDigit().foregroundColor(FAColor.ink3)
                    }
                }
            } else if error != nil {
                Button("重试") { Task { await start() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 160)
            } else {
                ProgressView().frame(height: 150)
            }
        }
        .padding(28)
        .frame(maxWidth: .infinity)
        .background(Color.white)
        .clipShape(RoundedRectangle(cornerRadius: 24))
        .overlay(RoundedRectangle(cornerRadius: 24).strokeBorder(FAColor.border, lineWidth: 1))
    }

    private func loadMyFamilies() async {
        guard session.isLoggedIn else { return }
        let mine = FAServices.forUser(session)
        // The first family call creates a family, so leave open invitations to the personal app.
        guard let invites = try? await mine.myInvites(), invites.isEmpty || FAServices.useMock else { return }
        myFamilies = ((try? await mine.families()) ?? []).filter(\.iAmHead)
    }

    /// Confirms this iPad's own code with the head's account; `poll` then picks up the token.
    private func connect(_ family: FAFamily) async {
        guard let p = pairing else { return }
        connecting = family.familyId
        error = nil
        do {
            _ = try await FAServices.forUser(session).bindDevice(family.familyId, pairingCode: p.pairingCode)
        } catch {
            connecting = nil
            self.error = error.faMessage
        }
    }

    private func spaced(_ code: String) -> String {
        code.count == 6 ? "\(code.prefix(3)) \(code.suffix(3))" : code
    }

    private func start() async {
        error = nil
        do {
            pairing = try await service.startPairing(deviceName: UIDevice.current.name)
        } catch {
            pairing = nil
            self.error = error.faMessage
        }
    }

    private func poll() async {
        guard let p = pairing else { return }
        let expires = FACalendar.parseLocal(p.expiresAt) ?? Date().addingTimeInterval(300)
        while !Task.isCancelled {
            secondsLeft = max(0, Int(expires.timeIntervalSince(FACalendar.now())))
            if secondsLeft == 0 { await start(); return }
            if let s = try? await service.pollPairing(code: p.pairingCode, pollSecret: p.pollSecret) {
                switch s.status {
                case .bound:
                    // The token is handed out once; if that answer got lost, begin again.
                    if s.deviceToken == nil { connecting = nil; await start() } else { finish(s) }
                    return
                case .expired: await start(); return
                case .waiting: break
                }
            }
            try? await Task.sleep(nanoseconds: 2_000_000_000)
        }
    }

    private func finish(_ s: FAPairingStatus) {
        guard let token = s.deviceToken, let fid = s.familyId else { return }
        FADeviceStore.shared.save(.init(familyId: fid, familyName: s.familyName ?? "我的家", deviceToken: token))
        if session.isLoggedIn { session.logout() }
    }

    private func qrImage(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}
