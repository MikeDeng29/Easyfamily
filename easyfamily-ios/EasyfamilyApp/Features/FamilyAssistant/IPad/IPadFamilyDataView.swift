import SwiftUI

/// Family data on the shared iPad: finances, bills and vehicles as the head sees them on their
/// phone, read-only and behind the PIN the head set. Locks itself after 60 s without a touch
/// and whenever it is closed or the app leaves the foreground.
struct IPadFamilyDataView: View {
    let service: FAService
    let familyName: String

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var unlock: FADeviceUnlock?
    @State private var tab: Tab = .finance
    @State private var month = Self.monthString(offset: 0)
    @State private var monthOffset = 0
    @State private var finance: FADeviceFinance?
    @State private var bills: [BillItemDto]?
    @State private var vehicles: [VehicleItemDto]?
    @State private var records: [Int64: [MaintenanceRecordDto]] = [:]
    @State private var error: String?
    @State private var lastTouch = Date()

    private enum Tab: Hashable { case finance, bills, vehicles }
    private static let idleLimit: TimeInterval = 60

    var body: some View {
        VStack(spacing: 0) {
            header
            if unlock == nil {
                PinPad(service: service) { unlock = $0; touched() }
            } else {
                content
            }
        }
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(FAColor.background.ignoresSafeArea())
        .contentShape(Rectangle())
        .simultaneousGesture(TapGesture().onEnded { touched() })
        .simultaneousGesture(DragGesture(minimumDistance: 10).onChanged { _ in touched() })
        .task(id: LoadKey(token: unlock?.unlockToken, tab: tab, month: month)) { await load() }
        .task { await idleLoop() }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { close() }
        }
    }

    // MARK: - Layout

    private var header: some View {
        HStack(spacing: 16) {
            Text("\(familyName) · 家庭数据").font(.system(size: 28, weight: .bold)).foregroundColor(FAColor.ink)
            Spacer()
            if unlock != nil {
                FASegmented(options: [
                    FASegmented<Tab>.Option(value: .finance, title: "财务"),
                    FASegmented<Tab>.Option(value: .bills, title: "账单"),
                    FASegmented<Tab>.Option(value: .vehicles, title: "车辆"),
                ], selection: $tab)
                .frame(width: 320)
            }
            Button { close() } label: {
                Label(unlock == nil ? "返回菜单" : "锁定并返回", systemImage: unlock == nil ? "chevron.left" : "lock.fill")
                    .font(.system(size: 16, weight: .semibold))
                    .padding(.horizontal, 18).frame(minHeight: 52)
                    .foregroundColor(FAColor.accent).background(FAColor.accentSoft).clipShape(Capsule())
            }
            .buttonStyle(.plain)
        }
        .padding(.top, 20)
        .padding(.bottom, 14)
    }

    @ViewBuilder
    private var content: some View {
        if tab != .vehicles { monthPicker }
        if let error {
            Spacer()
            Text(error).font(.system(size: 18)).foregroundColor(FAColor.ink2)
            Button("重试") { Task { await load() } }.buttonStyle(FASecondaryButtonStyle()).frame(width: 160).padding()
            Spacer()
        } else {
            ScrollView {
                switch tab {
                case .finance: if let finance { financePage(finance) } else { loading }
                case .bills: if let bills { billsPage(bills) } else { loading }
                case .vehicles: if let vehicles { vehiclesPage(vehicles) } else { loading }
                }
            }
        }
        Text("只能查看，修改请用手机 · 60 秒没操作会自动锁定")
            .font(.system(size: 13)).foregroundColor(FAColor.ink3).padding(.vertical, 10)
    }

    private var loading: some View { ProgressView().frame(maxWidth: .infinity, minHeight: 240) }

    private var monthPicker: some View {
        HStack(spacing: 12) {
            monthButton("chevron.left", label: "上个月", enabled: true) { moveMonth(-1) }
            Text(month.replacingOccurrences(of: "-", with: " 年 ") + " 月")
                .font(.system(size: 18, weight: .semibold)).foregroundColor(FAColor.ink).frame(minWidth: 140)
            monthButton("chevron.right", label: "下个月", enabled: monthOffset < 0) { moveMonth(1) }
            Spacer()
        }
        .padding(.bottom, 12)
    }

    private func monthButton(_ icon: String, label: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 17, weight: .semibold)).frame(width: 44, height: 44)
        }
        .disabled(!enabled)
        .accessibilityLabel(label)
    }

    // MARK: - Pages

    private func financePage(_ f: FADeviceFinance) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack(spacing: 12) {
                figure("净资产", f.report.netWorth)
                figure("总资产", f.report.totalAssets)
                figure("总负债", f.report.totalLiabilities)
                figure("每月还款", f.report.totalMonthlyPayment)
            }
            HStack(alignment: .top, spacing: 16) {
                list("资产", empty: "还没有记录资产", rows: f.report.assetBreakdown.map {
                    Row(id: "a\($0.id)", title: $0.name, subtitle: $0.note, value: Self.money($0.value))
                })
                list("负债", empty: "没有负债", rows: f.report.liabilityBreakdown.map {
                    Row(id: "l\($0.id)", title: $0.name,
                        subtitle: $0.monthlyPayment.map { "每月还 \(Self.money($0))" }, value: Self.money($0.balance))
                })
            }
            list("全家本月收支（合计：收入 \(Self.money(f.familyStats.totalIncome))，支出 \(Self.money(f.familyStats.totalExpense))）",
                 empty: "本月没有账单", rows: f.familyStats.members.map {
                Row(id: $0.memberId, title: $0.memberName, subtitle: $0.relation,
                    value: "收入 \(Self.money($0.income))  支出 \(Self.money($0.expense))")
            })
        }
    }

    private func billsPage(_ items: [BillItemDto]) -> some View {
        list("户主的账单", empty: "这个月没有账单", rows: items.map {
            let sign = $0.direction == "income" ? "+" : "-"
            return Row(id: "\($0.id)", title: $0.category, subtitle: [$0.billedAt, $0.note].compactMap { $0 }.joined(separator: " · "),
                       value: sign + Self.money(Decimal($0.amount)))
        })
    }

    private func vehiclesPage(_ items: [VehicleItemDto]) -> some View {
        VStack(spacing: 16) {
            if items.isEmpty { list("车辆", empty: "还没有添加车辆", rows: []) }
            ForEach(items) { v in
                list("\(v.plateNumber) · \(v.brand) \(v.model)", empty: "还没有保养记录", rows: (records[v.id] ?? []).map { r in
                    Row(id: "\(r.id)", title: r.items.isEmpty ? "保养" : r.items.map(\.itemName).joined(separator: "、"),
                        subtitle: [r.serviceDate, r.mileageKm.map { "\($0) 公里" }, r.shopName].compactMap { $0 }.joined(separator: " · "),
                        value: Self.money(Decimal(r.totalCost)))
                })
            }
        }
    }

    private struct Row: Identifiable {
        let id: String
        let title: String
        let subtitle: String?
        let value: String
    }

    private func figure(_ title: String, _ value: Decimal) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.system(size: 15)).foregroundColor(FAColor.ink2)
            Text(Self.money(value)).font(.system(size: 26, weight: .bold).monospacedDigit()).foregroundColor(FAColor.ink)
                .lineLimit(1).minimumScaleFactor(0.6)
        }
        .faCard(padding: 18)
    }

    private func list(_ title: String, empty: String, rows: [Row]) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(title).font(.system(size: 18, weight: .bold)).foregroundColor(FAColor.ink)
            if rows.isEmpty { Text(empty).font(.system(size: 16)).foregroundColor(FAColor.ink3) }
            ForEach(rows) { row in
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(row.title).font(.system(size: 17)).foregroundColor(FAColor.ink)
                        if let s = row.subtitle, !s.isEmpty { Text(s).font(.system(size: 14)).foregroundColor(FAColor.ink3) }
                    }
                    Spacer()
                    Text(row.value).font(.system(size: 17, weight: .semibold).monospacedDigit()).foregroundColor(FAColor.ink)
                }
                .accessibilityElement(children: .combine)
            }
        }
        .faCard(padding: 18)
    }

    // MARK: - Data

    private struct LoadKey: Equatable {
        let token: String?
        let tab: Tab
        let month: String
    }

    private func load() async {
        guard let token = unlock?.unlockToken else { return }
        error = nil
        do {
            switch tab {
            case .finance:
                finance = nil
                finance = try await service.deviceFinance(month: month, unlockToken: token)
            case .bills:
                bills = nil
                bills = try await service.deviceBills(month: month, unlockToken: token)
            case .vehicles:
                let list = try await service.deviceVehicles(unlockToken: token)
                for v in list { records[v.id] = try await service.deviceVehicleRecords(v.id, unlockToken: token) }
                vehicles = list
            }
        } catch is CancellationError {
            // Switched tab or month; the new load takes over.
        } catch let e as URLError where e.code == .cancelled {
        } catch {
            switch error.faCode {
            case "DEVICE_DATA_LOCKED": forget() // back to the PIN pad
            case "DEVICE_DATA_DISABLED", "UNAUTHORIZED": close()
            default: self.error = error.faMessage
            }
        }
    }

    private func moveMonth(_ by: Int) {
        monthOffset += by
        month = Self.monthString(offset: monthOffset)
    }

    private func touched() { lastTouch = Date() }

    private func forget() {
        unlock = nil
        finance = nil
        bills = nil
        vehicles = nil
        records = [:]
    }

    private func close() {
        if unlock != nil {
            let service = service
            Task { try? await service.lockDevice() }
        }
        forget()
        dismiss()
    }

    private func idleLoop() async {
        while !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            if Date().timeIntervalSince(lastTouch) >= Self.idleLimit {
                close()
                return
            }
        }
    }

    private static func monthString(offset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        let date = calendar.date(byAdding: .month, value: offset, to: FACalendar.now()) ?? FACalendar.now()
        let c = calendar.dateComponents([.year, .month], from: date)
        return String(format: "%04d-%02d", c.year!, c.month!)
    }

    private static func money(_ value: Decimal) -> String {
        "¥" + value.formatted(.number.precision(.fractionLength(0...2)))
    }
}

/// Six-digit PIN entry; submits by itself on the sixth digit.
private struct PinPad: View {
    let service: FAService
    let onUnlock: (FADeviceUnlock) -> Void

    @State private var pin = ""
    @State private var checking = false
    @State private var error: String?

    var body: some View {
        VStack(spacing: 24) {
            Spacer()
            Text("输入设备密码").font(.system(size: 26, weight: .bold)).foregroundColor(FAColor.ink)
            Text(error ?? "密码由户主在手机上设置").font(.system(size: 16))
                .foregroundColor(error == nil ? FAColor.ink2 : AppPalette.error)
            HStack(spacing: 18) {
                ForEach(0..<6, id: \.self) { i in
                    Circle().fill(i < pin.count ? FAColor.accent : FAColor.track).frame(width: 18, height: 18)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("已输入 \(pin.count) 位，共 6 位")
            Grid(horizontalSpacing: 18, verticalSpacing: 14) {
                ForEach([["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"]], id: \.self) { row in
                    GridRow { ForEach(row, id: \.self) { digit($0) } }
                }
                GridRow {
                    Color.clear.frame(width: 84, height: 64)
                    digit("0")
                    Button { if !pin.isEmpty { pin.removeLast() } } label: {
                        Image(systemName: "delete.left").font(.system(size: 24)).foregroundColor(FAColor.ink2).frame(width: 84, height: 64)
                    }
                    .accessibilityLabel("删除一位")
                }
            }
            .disabled(checking)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }

    private func digit(_ d: String) -> some View {
        Button {
            guard pin.count < 6 else { return }
            error = nil
            pin += d
            if pin.count == 6 { Task { await submit() } }
        } label: {
            Text(d).font(.system(size: 28, weight: .semibold)).foregroundColor(FAColor.ink)
                .frame(width: 84, height: 64).background(Color.white)
                .clipShape(RoundedRectangle(cornerRadius: 16))
        }
        .buttonStyle(.plain)
    }

    private func submit() async {
        checking = true
        defer { checking = false }
        do {
            onUnlock(try await service.unlockDevice(pin: pin))
        } catch {
            pin = ""
            self.error = error.faMessage
        }
    }
}
