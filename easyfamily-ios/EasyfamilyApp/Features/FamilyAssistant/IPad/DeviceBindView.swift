import SwiftUI
import CoreImage.CIFilterBuiltins

/// iPad side of binding a shared family device: show a 6-digit code and a QR code carrying the
/// same code, wait until the head enters it on their phone (大家庭 → 家庭设备), then keep the
/// device token. No personal account is signed in on the iPad.
struct DeviceBindView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var pairing: FAPairing?
    @State private var error: String?
    @State private var secondsLeft = 0

    private let service = FAServices.forGuest()

    var body: some View {
        VStack(spacing: 24) {
            HStack {
                Spacer()
                Button("取消") { dismiss() }.font(.system(size: 17)).foregroundColor(FAColor.accent).padding()
            }
            Spacer()
            Text("设为家庭共享设备").font(.system(size: 30, weight: .bold)).foregroundColor(FAColor.ink)
            Text("请户主在手机上打开 easyFamily → 大家庭 → 家庭设备，输入下面的 6 位数字。")
                .font(.system(size: 17)).foregroundColor(FAColor.ink2).multilineTextAlignment(.center).frame(maxWidth: 520)
            if let p = pairing {
                HStack(spacing: 40) {
                    if let img = qrImage(p.qrPayload) {
                        Image(uiImage: img).interpolation(.none).resizable().frame(width: 200, height: 200)
                            .padding(12).background(Color.white).clipShape(RoundedRectangle(cornerRadius: 16))
                            .accessibilityLabel("绑定二维码")
                    }
                    VStack(alignment: .leading, spacing: 10) {
                        Text(spaced(p.pairingCode))
                            .font(.system(size: 56, weight: .bold, design: .rounded).monospacedDigit())
                            .foregroundColor(FAColor.ink)
                            .accessibilityLabel("绑定码 \(p.pairingCode.map(String.init).joined(separator: " "))")
                        Text(secondsLeft > 0 ? "\(secondsLeft / 60):\(String(format: "%02d", secondsLeft % 60)) 后失效，失效会自动换一个" : "正在换新的绑定码…")
                            .font(.system(size: 15)).foregroundColor(FAColor.ink3)
                        HStack(spacing: 8) { ProgressView(); Text("等待户主确认…").foregroundColor(FAColor.ink2) }
                    }
                }
            } else if let error {
                Text(error).foregroundColor(AppPalette.error)
                Button("重试") { Task { await start() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 160)
            } else {
                ProgressView()
            }
            VStack(alignment: .leading, spacing: 6) {
                Text("• iPad 绑定的是家庭，不登录个人账号。换户主后仍有效，户主解绑后失效。")
                Text("• 在 iPad 上只能看菜单、点喜欢、加菜；点之前先选“我是谁”。")
                Text("• 不显示谁不在家、去了哪，也不显示忌口和过敏。")
                Text("• 账单、资产和车辆默认不显示。户主在手机上设置密码后，输入密码才能看。")
            }
            .font(.system(size: 14)).foregroundColor(FAColor.ink2).frame(maxWidth: 560, alignment: .leading)
            if FAServices.useMock {
                Button("演示：直接绑定到示例家庭") {
                    let s = FAMockService.shared.demoPairingStatus()
                    finish(s)
                }
                .font(.system(size: 14)).foregroundColor(FAColor.ink3)
            }
            Spacer()
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(FAColor.background)
        .task { await start() }
        .task(id: pairing?.pairingCode) { await poll() }
    }

    private func spaced(_ code: String) -> String {
        code.count == 6 ? "\(code.prefix(3)) \(code.suffix(3))" : code
    }

    private func start() async {
        error = nil
        do {
            pairing = try await service.startPairing(deviceName: UIDevice.current.name)
        } catch {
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
                case .bound: finish(s); return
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
        dismiss()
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
