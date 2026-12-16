import SwiftUI

/// 菜品详情 (board 3): ingredients for the meal's headcount, steps, likes, 换一道 and 移出菜单
/// with an undo toast. Dishes a family member added can only be removed, not swapped.
struct DishDetailView: View {
    let service: FAService
    let itemId: String
    var readOnly = false
    /// Called after a change so the menu reloads.
    var onChange: () -> Void = {}

    @State private var detail: FADishDetail?
    @State private var error: String?
    @State private var removed = false
    @State private var working = false
    @State private var toast: FAToastState?

    init(service: FAService, itemId: String, readOnly: Bool = false, onChange: @escaping () -> Void = {}) {
        self.service = service
        self.itemId = itemId
        self.readOnly = readOnly
        self.onChange = onChange
    }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                if let d = detail {
                    content(d).padding(20)
                } else if let error {
                    Text(error).font(.system(size: 14)).foregroundColor(FAColor.ink2).padding(.top, 80)
                } else {
                    ProgressView().padding(.top, 80)
                }
            }
            if let d = detail, !readOnly { actionBar(d.item) }
        }
        .background(FAColor.background)
        .navigationBarTitleDisplayMode(.inline)
        .faToast($toast)
        .task { await load() }
    }

    private func load() async {
        do {
            detail = try await service.itemDetail(itemId)
            error = nil
        } catch {
            self.error = error.faMessage
        }
    }

    // MARK: - Content

    private func content(_ d: FADishDetail) -> some View {
        let item = d.item
        return VStack(alignment: .leading, spacing: 18) {
            HStack(alignment: .top, spacing: 12) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(item.dishName)
                        .font(.system(size: 26, weight: .bold)).foregroundColor(FAColor.ink)
                        .strikethrough(removed, color: FAColor.ink3)
                    HStack(spacing: 8) {
                        Text("\(FACalendar.weekdayLabel(item.date, relative: false)) \(FACalendar.monthDay(item.date)) \(item.mealType.label) · \(d.servings) 人份")
                            .font(.system(size: 13)).foregroundColor(FAColor.ink2)
                        if let t = item.tagText { FATag(text: t, style: item.isManual ? .family : .reason) }
                    }
                }
                Spacer()
                likePill(item)
            }

            HStack(spacing: 8) {
                fact("用时", item.cookMinutes.map { "约 \($0) 分钟" } ?? "—")
                fact("类别", categoryLabel(item.category))
                fact("喜欢", likedByText(item))
            }

            VStack(alignment: .leading, spacing: 8) {
                FASectionTitle(text: "食材（\(d.servings) 人份）")
                VStack(spacing: 0) {
                    ForEach(Array(d.ingredients.enumerated()), id: \.offset) { i, ing in
                        HStack {
                            Text(ing.name).font(.system(size: 15)).foregroundColor(FAColor.ink)
                            Spacer()
                            Text(ing.quantity).font(.system(size: 15)).foregroundColor(FAColor.ink2)
                        }
                        .frame(minHeight: 40)
                        if i < d.ingredients.count - 1 { Divider().overlay(FAColor.divider) }
                    }
                }
                .faCard(padding: 14)
            }

            VStack(alignment: .leading, spacing: 8) {
                FASectionTitle(text: "做法")
                VStack(alignment: .leading, spacing: 10) {
                    ForEach(Array(d.steps.enumerated()), id: \.offset) { i, step in
                        HStack(alignment: .top, spacing: 10) {
                            Text("\(i + 1)").font(.system(size: 13, weight: .bold)).foregroundColor(FAColor.coralInk)
                                .frame(width: 24, height: 24).background(FAColor.accentSoft).clipShape(Circle())
                            Text(step).font(.system(size: 15)).foregroundColor(FAColor.ink).lineSpacing(3)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
                .faCard(padding: 14)
            }
        }
    }

    private func fact(_ key: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(key).font(.system(size: 11)).foregroundColor(FAColor.ink3)
            Text(value).font(.system(size: 14, weight: .bold)).foregroundColor(FAColor.ink).lineLimit(1).minimumScaleFactor(0.8)
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.white)
        .clipShape(RoundedRectangle(cornerRadius: 12))
    }

    private func categoryLabel(_ c: String?) -> String {
        switch c {
        case "MEAT": return "荤菜"
        case "VEG": return "素菜"
        case "SOUP": return "汤"
        case "STAPLE": return "主食"
        case nil: return "家人添加"
        default: return "其他"
        }
    }

    private func likedByText(_ item: FAMenuItem) -> String {
        let names = (item.likedBy ?? []).map(\.displayName)
        if names.isEmpty { return item.likeCount > 0 ? "\(item.likeCount) 人" : "还没有" }
        return names.prefix(3).joined(separator: "、") + (names.count > 3 ? " 等" : "")
    }

    private func likePill(_ item: FAMenuItem) -> some View {
        Button {
            Task { await toggleLike(item) }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: item.likedByMe ? "heart.fill" : "heart")
                Text("\(item.likeCount)").monospacedDigit()
            }
            .font(.system(size: 15, weight: .bold))
            .foregroundColor(FAColor.coralInk)
            .padding(.horizontal, 14)
            .frame(minHeight: 44)
            .background(item.likedByMe ? FAColor.accentSoft : Color.white)
            .overlay(Capsule().stroke(item.likedByMe ? FAColor.accent : FAColor.border, lineWidth: 1.5))
            .clipShape(Capsule())
        }
        .buttonStyle(.plain)
        .disabled(readOnly || removed)
        .accessibilityLabel("喜欢\(item.dishName)\(item.likedByMe ? "，我已喜欢，再点取消" : "")，\(item.likeCount) 人喜欢")
    }

    // MARK: - Actions

    private func actionBar(_ item: FAMenuItem) -> some View {
        VStack(spacing: 6) {
            HStack(spacing: 10) {
                Button("换一道") { Task { await swap(item) } }
                    .buttonStyle(FASecondaryButtonStyle())
                    .disabled(!item.canSwap || working || removed)
                    .opacity(item.canSwap ? 1 : 0.45)
                Button("移出菜单") { Task { await remove(item) } }
                    .buttonStyle(FASecondaryButtonStyle())
                    .disabled(!item.canDelete || working || removed)
            }
            if item.isManual {
                Text("家人加的菜只能移出，不能换一道").font(.system(size: 12)).foregroundColor(FAColor.ink3)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 10)
        .padding(.bottom, 8)
        .background(Color.white.shadow(.drop(color: FAColor.ink.opacity(0.06), radius: 4, y: -1)))
    }

    private func toggleLike(_ item: FAMenuItem) async {
        let liked = !item.likedByMe
        detail?.item.likedByMe = liked
        detail?.item.likeCount += liked ? 1 : -1
        do {
            detail?.item = try await service.setLike(item.itemId, liked: liked, actingMemberId: nil)
            onChange()
        } catch {
            detail?.item = item
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func swap(_ item: FAMenuItem) async {
        working = true
        defer { working = false }
        do {
            let fresh = try await service.swapItem(item.itemId)
            await load()
            onChange()
            toast = FAToastState(text: "已换成\(fresh.dishName)", actionTitle: "撤销") {
                Task {
                    _ = try? await service.undoSwap(item.itemId)
                    await load()
                    onChange()
                }
            }
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }

    private func remove(_ item: FAMenuItem) async {
        working = true
        defer { working = false }
        do {
            let result = try await service.deleteItem(item.itemId)
            removed = true
            onChange()
            let text = "已移出\(FACalendar.weekdayLabel(item.date))\(item.mealType.label)"
            if result.undoToken != nil {
                toast = FAToastState(text: text, actionTitle: "撤销") {
                    Task {
                        do {
                            _ = try await service.restoreItem(item.itemId)
                            removed = false
                            await load()
                            onChange()
                        } catch {
                            toast = FAToastState(text: error.faMessage)
                        }
                    }
                }
            } else {
                toast = FAToastState(text: text)
            }
        } catch {
            toast = FAToastState(text: error.faMessage)
        }
    }
}
