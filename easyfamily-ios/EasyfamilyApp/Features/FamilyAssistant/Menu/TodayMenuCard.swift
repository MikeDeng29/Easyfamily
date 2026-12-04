import SwiftUI

/// 今日菜单 card on the easyFamily home page (board 0). Tapping opens the family menu.
struct TodayMenuCard: View {
    @EnvironmentObject private var context: FamilyContext
    @State private var today: FAMenuDay?
    @State private var season: String?
    @State private var status: MenuStatus?
    @State private var loading = true
    @State private var offline = false

    var body: some View {
        NavigationLink {
            FamilyMenuView(service: context.service, familyId: context.current?.familyId)
        } label: {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Image(systemName: "fork.knife").foregroundColor(FAColor.green)
                    Text("今日菜单" + (context.current.map { " · \($0.name)" } ?? ""))
                        .font(.subheadline).bold().foregroundColor(FAColor.green).lineLimit(1)
                    Spacer()
                    Text("本周菜单").font(.caption).foregroundColor(FAColor.ink3)
                    Image(systemName: "chevron.right").font(.caption).foregroundColor(FAColor.ink3)
                }
                if loading {
                    ForEach(0..<3, id: \.self) { _ in
                        RoundedRectangle(cornerRadius: 4).fill(FAColor.green.opacity(0.15)).frame(height: 16)
                    }
                } else if let day = today, status == .generated {
                    ForEach(day.meals) { meal in row(meal) }
                    if let s = season, !s.isEmpty {
                        Text(s).font(.caption).foregroundColor(FAColor.ink2).lineLimit(1)
                    }
                    if offline { Text("离线，显示的是上次的菜单").font(.caption2).foregroundColor(FAColor.ink3) }
                } else {
                    HStack(spacing: 8) {
                        Image(systemName: "sparkles").foregroundColor(FAColor.green.opacity(0.6))
                        Text("本周菜单还没排，点这里生成").font(.subheadline).foregroundColor(FAColor.ink2)
                    }
                }
            }
            .padding(16)
            .background(FAColor.greenSoft)
            .clipShape(RoundedRectangle(cornerRadius: 16))
        }
        .buttonStyle(.plain)
        .task(id: "\(context.current?.familyId ?? "")-\(context.menuRevision)") { await load() }
    }

    private func row(_ meal: FAMenuMeal) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(meal.mealType.label).font(.caption).bold().foregroundColor(FAColor.mealBadge(meal.mealType).fg).frame(width: 30, alignment: .leading)
            if meal.items.isEmpty {
                Text(meal.headcount == 0 ? "不在家吃" : "还没有菜").font(.subheadline).foregroundColor(FAColor.ink3)
            } else {
                (Text(meal.items.map(\.dishName).joined(separator: " · ")).foregroundColor(FAColor.ink)
                 + Text(meal.mealType == .breakfast ? "" : "（\(meal.headcount) 人）").foregroundColor(FAColor.ink3))
                    .font(.subheadline)
                    .lineLimit(2)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func load() async {
        await context.ensureLoaded()
        let fid = context.current?.familyId
        let scope = fid ?? "default"
        do {
            let m = try await context.service.weekMenu(familyId: fid, weekOf: FACalendar.weekOf(offset: 0))
            FAMenuCache.save(m, scope: scope)
            apply(m)
            offline = false
        } catch {
            if let cached = FAMenuCache.load(scope: scope, weekOf: FACalendar.weekOf(offset: 0)) {
                apply(cached.menu)
                offline = error.faIsOffline
            }
        }
        loading = false
    }

    private func apply(_ m: FAWeekMenu) {
        today = m.day(FACalendar.today)
        season = m.seasonTip.map { String($0.split(separator: "；").first ?? Substring($0)) }
        status = m.status
    }
}
