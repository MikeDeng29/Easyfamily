import SwiftUI

@Observable
final class FinanceViewModel {
    var healthReport: FinancialHealthReport? = nil
    var familyStats: FamilyBillStats? = nil
    var selectedMonth: String = {
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM"
        return formatter.string(from: Date())
    }()
    var isLoading = false
    var error: String? = nil

    var owner: FinanceOwner = .mine
    var sharedBy: String? = nil      // 把财务分享给我的人
    var isHead = true                // 全家收支只有户主能看

    func load(token: String) async {
        let (requestedOwner, requestedMonth) = (owner, selectedMonth)
        isLoading = true
        error = nil
        healthReport = nil
        async let roleTask = try? APIService.getFinanceRole(token: token)
        async let reportTask = APIService.getFinancialHealthReport(token: token, month: requestedMonth, owner: requestedOwner)
        async let statsTask = try? APIService.getFamilyBillStats(token: token, month: requestedMonth)
        let (role, stats) = await (roleTask, statsTask)
        let report: Result<FinancialHealthReport, Error>
        do { report = .success(try await reportTask) } catch { report = .failure(error) }

        guard requestedOwner == owner, requestedMonth == selectedMonth else { return } // 加载期间切换了
        if let role {
            isHead = role.role == "head"
            sharedBy = role.sharedByName
            if sharedBy == nil, owner == .shared { // 对方撤销了授权，回到自己的
                owner = .mine
                return
            }
        }
        familyStats = stats
        switch report {
        case .success(let r): healthReport = r
        case .failure(let e): error = "加载失败：\(e.localizedDescription)"
        }
        isLoading = false
    }
}

/// “我的 / 某某的”切换。没有人把财务分享给我时不显示。
struct FinanceOwnerPicker: View {
    let sharedBy: String?
    @Binding var owner: FinanceOwner

    var body: some View {
        if let sharedBy {
            VStack(alignment: .leading, spacing: 6) {
                Picker("查看谁的财务", selection: $owner) {
                    Text("我的").tag(FinanceOwner.mine)
                    Text("\(sharedBy)的").tag(FinanceOwner.shared)
                }
                .pickerStyle(.segmented)
                if owner == .shared {
                    Text("\(sharedBy)分享给你查看，不能修改")
                        .font(.caption)
                        .foregroundColor(AppPalette.textSecondary)
                }
            }
        }
    }
}
