import SwiftUI

struct WeeklyMenuView: View {
    @EnvironmentObject private var session: AuthSession
    @StateObject private var viewModel = WeeklyMenuViewModel()
    @State private var showAddSheet = false

    private let vegGreen = Color(hex: 0x2E7D32)
    private let softGreen = Color(hex: 0xE8F5E9)

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                Picker("周", selection: Binding(
                    get: { viewModel.weekOffset },
                    set: { offset in
                        guard let token = session.accessToken else { return }
                        Task { await viewModel.switchWeek(to: offset, token: token) }
                    }
                )) {
                    Text("本周").tag(0)
                    Text("下周").tag(1)
                }
                .pickerStyle(.segmented)

                if viewModel.loading {
                    VStack(spacing: 12) {
                        ProgressView()
                        Text("正在为您生成本周菜单…")
                            .font(.subheadline)
                            .foregroundColor(AppPalette.textSecondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 60)
                } else if let error = viewModel.error {
                    VStack(spacing: 12) {
                        Image(systemName: "exclamationmark.triangle")
                            .font(.system(size: 32))
                            .foregroundColor(AppPalette.amber)
                        Text(error)
                            .font(.subheadline)
                            .foregroundColor(AppPalette.textSecondary)
                            .multilineTextAlignment(.center)
                        Button("重试") {
                            guard let token = session.accessToken else { return }
                            Task { await viewModel.refresh(token: token) }
                        }
                        .foregroundColor(vegGreen)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 60)
                } else if let menu = viewModel.menu {
                    headerCard(menu: menu)
                    if menu.generated == false {
                        Text(viewModel.weekOffset == 0
                             ? "本周菜单暂未生成，可点击右上角 + 添加菜品"
                             : "下周菜单将在周日下午自动生成，也可以先添加想吃的菜")
                            .font(.footnote)
                            .foregroundColor(AppPalette.textSecondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    ForEach(menu.days, id: \.date) { day in
                        dayCard(day: day)
                    }
                    Spacer(minLength: 32)
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 12)
        }
        .background(AppPalette.background)
        .navigationTitle("家庭菜单")
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    showAddSheet = true
                } label: {
                    Image(systemName: "plus")
                }
                .disabled(viewModel.menu == nil)
            }
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    guard let token = session.accessToken else { return }
                    Task { await viewModel.refresh(token: token) }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .disabled(viewModel.loading)
            }
        }
        .sheet(isPresented: $showAddSheet) {
            if let menu = viewModel.menu {
                AddDishSheet(days: menu.days) { date, meal, name in
                    guard let token = session.accessToken else { return false }
                    return await viewModel.addDish(token: token, date: date, mealType: meal, dishName: name)
                }
            }
        }
        .alert("操作失败", isPresented: Binding(
            get: { viewModel.actionError != nil },
            set: { if !$0 { viewModel.actionError = nil } }
        )) {
            Button("好", role: .cancel) {}
        } message: {
            Text(viewModel.actionError ?? "")
        }
        .task {
            if viewModel.menu == nil, let token = session.accessToken {
                await viewModel.load(token: token)
            }
        }
    }

    private func headerCard(menu: WeeklyMenuResponse) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Image(systemName: "leaf.fill")
                    .foregroundColor(vegGreen)
                Text(menu.city.isEmpty ? "家庭菜单" : "\(menu.city) · 家庭菜单")
                    .font(.headline)
                    .foregroundColor(AppPalette.textPrimary)
                Spacer()
                Text(weekLabel(from: menu.weekOf))
                    .font(.caption)
                    .foregroundColor(AppPalette.textSecondary)
            }
            if !menu.seasonTip.isEmpty {
                Text(menu.seasonTip)
                    .font(.subheadline)
                    .foregroundColor(AppPalette.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(16)
        .background(softGreen)
        .cornerRadius(14)
    }

    private func dayCard(day: DayMenuDto) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(day.dayLabel)
                    .font(.headline)
                    .foregroundColor(AppPalette.textPrimary)
                Spacer()
                Text(shortDate(from: day.date))
                    .font(.caption)
                    .foregroundColor(AppPalette.textSecondary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)

            Divider()

            mealSection(day: day, meal: .breakfast, icon: "sunrise.fill", color: AppPalette.amber, fallback: day.breakfast)
            Divider().padding(.leading, 52)
            mealSection(day: day, meal: .lunch, icon: "sun.max.fill", color: AppPalette.coral, fallback: day.lunch)
            Divider().padding(.leading, 52)
            mealSection(day: day, meal: .dinner, icon: "moon.fill", color: AppPalette.violet, fallback: day.dinner)

            if !day.keyVegetables.isEmpty {
                Divider()
                HStack(spacing: 6) {
                    Image(systemName: "leaf")
                        .font(.caption)
                        .foregroundColor(vegGreen)
                    Text("当季时蔬：")
                        .font(.caption)
                        .foregroundColor(AppPalette.textSecondary)
                    Text(day.keyVegetables.joined(separator: "、"))
                        .font(.caption)
                        .foregroundColor(vegGreen)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
            }
        }
        .background(AppPalette.surface)
        .cornerRadius(14)
    }

    private func mealSection(day: DayMenuDto, meal: MealType, icon: String, color: Color, fallback: String) -> some View {
        let items = day.items(for: meal)
        return HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 14))
                .foregroundColor(color)
                .frame(width: 28)
                .padding(.top, 1)
            VStack(alignment: .leading, spacing: 6) {
                Text(meal.label)
                    .font(.caption)
                    .foregroundColor(AppPalette.textSecondary)
                if items.isEmpty {
                    if fallback.isEmpty {
                        Text("暂无安排")
                            .font(.subheadline)
                            .foregroundColor(AppPalette.textSecondary.opacity(0.6))
                    } else {
                        dishRow(name: fallback, item: nil)
                    }
                } else {
                    ForEach(items) { item in
                        dishRow(name: item.dishName, item: item)
                    }
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
    }

    private func dishRow(name: String, item: MenuItemDto?) -> some View {
        HStack(alignment: .top, spacing: 6) {
            Text(name)
                .font(.subheadline)
                .foregroundColor(AppPalette.textPrimary)
                .fixedSize(horizontal: false, vertical: true)
            if item?.isManual == true {
                Text("家人添加")
                    .font(.caption2)
                    .foregroundColor(vegGreen)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(softGreen)
                    .cornerRadius(6)
            }
            Spacer()
            let liked = viewModel.likedDishes.contains(name)
            Button {
                guard let token = session.accessToken else { return }
                viewModel.toggleLike(token: token, dishName: name)
            } label: {
                Image(systemName: liked ? "heart.fill" : "heart")
                    .font(.system(size: 14))
                    .foregroundColor(liked ? AppPalette.coral : AppPalette.textSecondary.opacity(0.4))
            }
            .buttonStyle(.borderless)
            .padding(.top, 2)
        }
        .contextMenu {
            if let item, item.isManual {
                Button(role: .destructive) {
                    guard let token = session.accessToken else { return }
                    Task { await viewModel.deleteDish(token: token, item: item) }
                } label: {
                    Label("从菜单移除", systemImage: "trash")
                }
            }
        }
    }

    private func weekLabel(from weekOf: String) -> String {
        guard !weekOf.isEmpty else { return "" }
        return weekOf.prefix(10).description
    }

    private func shortDate(from date: String) -> String {
        guard date.count >= 10 else { return date }
        let mmdd = date.dropFirst(5).prefix(5)
        return String(mmdd).replacingOccurrences(of: "-", with: "/")
    }
}

/// Sheet for adding a dish to the shared family menu.
private struct AddDishSheet: View {
    let days: [DayMenuDto]
    let onSave: (String, MealType, String) async -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var selectedDate: String = ""
    @State private var meal: MealType = .dinner
    @State private var dishName = ""
    @State private var saving = false

    var body: some View {
        NavigationStack {
            Form {
                Picker("日期", selection: $selectedDate) {
                    ForEach(days, id: \.date) { day in
                        Text("\(day.dayLabel) \(day.date.suffix(5))").tag(day.date)
                    }
                }
                Picker("餐次", selection: $meal) {
                    ForEach(MealType.allCases) { m in
                        Text(m.label).tag(m)
                    }
                }
                .pickerStyle(.segmented)
                TextField("菜名，例如：番茄炒蛋", text: $dishName)
            }
            .navigationTitle("添加菜品")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("添加") {
                        saving = true
                        Task {
                            let ok = await onSave(selectedDate, meal, dishName)
                            saving = false
                            if ok { dismiss() }
                        }
                    }
                    .disabled(saving || selectedDate.isEmpty
                              || dishName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                              || dishName.count > 100)
                }
            }
            .onAppear {
                if selectedDate.isEmpty {
                    selectedDate = todayInWeek() ?? days.first?.date ?? ""
                }
            }
        }
    }

    private func todayInWeek() -> String? {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "Asia/Shanghai")
        f.dateFormat = "yyyy-MM-dd"
        let today = f.string(from: Date())
        return days.first(where: { $0.date == today })?.date
    }
}
