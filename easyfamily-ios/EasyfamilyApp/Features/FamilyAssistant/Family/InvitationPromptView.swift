import SwiftUI

/// Shown right after login when someone has invited my phone number: answer before a new
/// family is created for me (登录后先查有没有家庭邀请，再决定是否新建家庭).
struct InvitationPromptView: View {
    @EnvironmentObject private var context: FamilyContext
    @State private var working = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("家人邀请你加入他们的家。加入后，你们一起看每周菜单、加想吃的菜。")
                        .font(.system(size: 14)).foregroundColor(FAColor.ink2)
                    ForEach(context.pendingInvites) { inv in
                        VStack(alignment: .leading, spacing: 10) {
                            Text("\(inv.inviterName) 邀请你加入「\(inv.familyName)」").font(.system(size: 17, weight: .bold)).foregroundColor(FAColor.ink)
                            Text("加入后你是“\(inv.displayName)”").font(.system(size: 13)).foregroundColor(FAColor.ink2)
                            HStack(spacing: 10) {
                                Button("拒绝") { Task { await respond(inv, accept: false) } }.buttonStyle(FASecondaryButtonStyle())
                                Button("确认加入") { Task { await respond(inv, accept: true) } }.buttonStyle(FAPrimaryButtonStyle())
                            }
                            .disabled(working)
                        }
                        .faCard()
                    }
                    if let error { Text(error).font(.system(size: 13)).foregroundColor(AppPalette.error) }
                    Button(context.families.isEmpty ? "以后再说，先建我自己的家" : "以后再说") {
                        Task { await context.finishInvites(postponed: context.pendingInvites.map(\.code)) }
                    }
                    .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent).frame(maxWidth: .infinity, minHeight: 44)
                    Text("以后也可以在“大家庭 → 切换”里接受。").font(.system(size: 12)).foregroundColor(FAColor.ink3).frame(maxWidth: .infinity)
                }
                .padding(20)
            }
            .background(FAColor.background)
            .navigationTitle("有家人邀请你")
            .navigationBarTitleDisplayMode(.inline)
        }
        .interactiveDismissDisabled()
    }

    private func respond(_ inv: FAInvite, accept: Bool) async {
        working = true
        defer { working = false }
        do {
            if accept {
                _ = try await context.service.acceptInvite(code: inv.code, setDefault: true)
                let rest = context.pendingInvites.filter { $0.code != inv.code }.map(\.code)
                await context.finishInvites(postponed: rest)
            } else {
                try await context.service.declineInvite(code: inv.code)
                if context.pendingInvites.count <= 1 { await context.finishInvites() }
                else { await context.finishInvites(postponed: context.pendingInvites.filter { $0.code != inv.code }.map(\.code)) }
            }
        } catch {
            self.error = error.faMessage
        }
    }
}
