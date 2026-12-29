import SwiftUI

/// One meal, opened from the board: like a dish, read how to cook it, or add one.
struct IPadMealPanel: View {
    let date: String
    let meal: FAMenuMeal
    let isLiked: (FAMenuItem) -> Bool
    let like: (FAMenuItem) -> Void
    let recipe: (FAMenuItem) -> Void
    let add: () -> Void
    let close: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.35).ignoresSafeArea().onTapGesture(perform: close)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("\(FACalendar.weekdayLabel(date))\(meal.mealType.label)")
                            .font(.system(size: 30, weight: .bold)).foregroundColor(FAColor.ink)
                        Text(subtitle).font(.system(size: 16)).foregroundColor(FAColor.ink2)
                    }
                    Spacer()
                    Button(action: close) {
                        Image(systemName: "xmark").font(.system(size: 18, weight: .semibold)).foregroundColor(FAColor.ink2)
                            .frame(width: 48, height: 48).background(FAColor.track).clipShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("关闭")
                }
                if meal.items.isEmpty {
                    Text(meal.headcount == 0 ? "这餐没人在家吃" : "这餐还没有菜").font(.system(size: 18)).foregroundColor(FAColor.ink2)
                        .frame(maxWidth: .infinity, minHeight: 100)
                } else {
                    ViewThatFits(in: .vertical) {
                        dishes
                        ScrollView { dishes }
                    }
                }
                Button(action: add) { Label("加一道菜", systemImage: "plus") }
                    .buttonStyle(FAPrimaryButtonStyle())
                Text("换菜、删菜和改设置请用手机").font(.system(size: 14)).foregroundColor(FAColor.ink3)
                    .frame(maxWidth: .infinity)
            }
            .padding(28)
            .frame(maxWidth: 620)
            .background(Color.white)
            .clipShape(RoundedRectangle(cornerRadius: 28))
            .padding(24)
            .accessibilityAddTraits(.isModal)
        }
    }

    private var subtitle: String {
        var parts = [FACalendar.monthDay(date), meal.headcount == 0 ? "不在家吃" : "\(meal.headcount) 人吃"]
        if let a = meal.adjustment { parts.append("已按 \(a.headcount) 人调整") }
        return parts.joined(separator: " · ")
    }

    private var dishes: some View {
        VStack(spacing: 0) {
            ForEach(meal.items) { item in
                HStack(spacing: 8) {
                    Button { recipe(item) } label: {
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.dishName).font(.system(size: 22, weight: .semibold)).foregroundColor(FAColor.ink)
                                    .multilineTextAlignment(.leading)
                                if let tag = item.tag(in: meal) { FATag(text: tag.0, style: tag.1) }
                            }
                            Spacer(minLength: 8)
                            Text(item.cookMinutes.map { "做法 · \($0) 分钟" } ?? "做法").font(.system(size: 15)).foregroundColor(FAColor.ink2)
                            Image(systemName: "chevron.right").font(.system(size: 13, weight: .semibold)).foregroundColor(FAColor.ink3)
                        }
                        .frame(minHeight: 64)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    FALikeButton(count: item.likeCount, liked: isLiked(item), name: item.dishName) { like(item) }
                        .scaleEffect(1.25)
                        .frame(width: 64, height: 64)
                }
                if item.id != meal.items.last?.id { Divider().overlay(FAColor.divider) }
            }
        }
    }
}
