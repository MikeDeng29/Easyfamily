import SwiftUI
import VisionKit

/// An invite link opened before login: show who invited me, then log in to answer it.
/// The link stays pending, so after login it comes up in the invitation prompt.
struct GuestInviteSheet: View {
    let code: String
    let service: FAService
    let onLogin: () -> Void
    let onClose: () -> Void

    @State private var invite: FAInvite?
    @State private var error: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if let inv = invite {
                Text("\(inv.inviterName) 邀请你加入「\(inv.familyName)」").font(.system(size: 19, weight: .bold)).foregroundColor(FAColor.ink)
                Text("加入后你是“\(inv.displayName)”，和家人一起看每周菜单、加想吃的菜。")
                    .font(.system(size: 14)).foregroundColor(FAColor.ink2)
                Button("登录后确认加入", action: onLogin).buttonStyle(FAPrimaryButtonStyle())
                Button("先不加入", action: onClose).buttonStyle(FASecondaryButtonStyle())
            } else if let error {
                Text(error).font(.system(size: 15)).foregroundColor(FAColor.ink2)
                Button("知道了", action: onClose).buttonStyle(FASecondaryButtonStyle())
            } else {
                ProgressView().frame(maxWidth: .infinity, minHeight: 120)
            }
        }
        .padding(24)
        .frame(maxHeight: .infinity, alignment: .top)
        .task {
            do {
                let inv = try await service.invitePreview(code: code)
                if inv.status == "PENDING" { invite = inv } else { error = FAErrorText.text(for: "INVITE_INVALID") }
            } catch {
                self.error = error.faMessage
            }
        }
    }
}

/// Camera QR scanner for the code an unbound iPad shows. Returns the 6-digit pairing code.
struct PairingScannerView: View {
    let onCode: (String) -> Void
    @Environment(\.dismiss) private var dismiss

    @MainActor static var isAvailable: Bool { DataScannerViewController.isSupported && DataScannerViewController.isAvailable }

    var body: some View {
        NavigationStack {
            ScannerRepresentable { payload in
                if let code = Self.pairingCode(from: payload) {
                    dismiss()
                    onCode(code)
                }
            }
            .ignoresSafeArea()
            .overlay(alignment: .bottom) {
                Text("对准 iPad 上的二维码").font(.system(size: 15, weight: .semibold)).foregroundColor(.white)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(.black.opacity(0.6)).clipShape(Capsule())
                    .padding(.bottom, 40)
            }
            .navigationTitle("扫码绑定 iPad")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
            }
        }
    }

    static func pairingCode(from payload: String) -> String? {
        if let url = URL(string: payload), case .bindDevice(let code) = FADeepLink(url: url) { return code }
        let digits = payload.filter(\.isNumber)
        return digits.count == 6 && digits.count == payload.count ? digits : nil
    }
}

private struct ScannerRepresentable: UIViewControllerRepresentable {
    let onPayload: (String) -> Void

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let vc = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])],
                                           qualityLevel: .balanced, isHighlightingEnabled: true)
        vc.delegate = context.coordinator
        try? vc.startScanning()
        return vc
    }

    func updateUIViewController(_ vc: DataScannerViewController, context: Context) {
        if !vc.isScanning { try? vc.startScanning() }
    }

    static func dismantleUIViewController(_ vc: DataScannerViewController, coordinator: Coordinator) {
        vc.stopScanning()
    }

    func makeCoordinator() -> Coordinator { Coordinator(onPayload: onPayload) }

    @MainActor
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onPayload: (String) -> Void
        private var done = false
        init(onPayload: @escaping (String) -> Void) { self.onPayload = onPayload }

        func dataScanner(_ scanner: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]) {
            guard !done else { return }
            for case .barcode(let code) in items {
                guard let payload = code.payloadStringValue, PairingScannerView.pairingCode(from: payload) != nil else { continue }
                done = true
                onPayload(payload)
                return
            }
        }
    }
}
