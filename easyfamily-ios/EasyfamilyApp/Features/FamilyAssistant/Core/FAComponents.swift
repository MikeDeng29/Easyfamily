import SwiftUI

/// Colours from the family-assistant mockups (design/family-assistant). The accent is a darker
/// coral than AppPalette.coral so white text on it passes contrast.
enum FAColor {
    static let accent = Color(hex: 0xC24E31)
    static let accentSoft = Color(hex: 0xFFF0EB)
    static let ink = Color(hex: 0x2D2535)
    static let ink2 = Color(hex: 0x5E5466)
    static let ink3 = Color(hex: 0x6F6478)
    static let border = Color(hex: 0xE6E0EA)
    static let track = Color(hex: 0xF0EDF2)
    static let divider = Color(hex: 0xF4F1F5)
    static let background = Color(hex: 0xFFFBFA)
    static let amberSoft = Color(hex: 0xFFF6E3)
    static let amberInk = Color(hex: 0x8A5A00)
    static let coralInk = Color(hex: 0xB2442A)
    static let violetSoft = Color(hex: 0xF3EEFF)
    static let violetInk = Color(hex: 0x6D3FD6)
    static let green = Color(hex: 0x2E7D32)
    static let greenSoft = Color(hex: 0xE8F5E9)

    static func mealBadge(_ meal: MealKind) -> (bg: Color, fg: Color) {
        switch meal {
        case .breakfast: return (amberSoft, amberInk)
        case .lunch: return (accentSoft, coralInk)
        case .dinner: return (violetSoft, violetInk)
        }
    }
}

enum FATagStyle {
    case family, added, reason

    var colors: (bg: Color, fg: Color) {
        switch self {
        case .family: return (FAColor.greenSoft, FAColor.green)
        case .added: return (FAColor.violetSoft, FAColor.violetInk)
        case .reason: return (FAColor.amberSoft, FAColor.amberInk)
        }
    }
}

struct FATag: View {
    let text: String
    var style: FATagStyle = .reason

    var body: some View {
        Text(text)
            .font(.system(size: 12))
            .lineLimit(1)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(style.colors.bg)
            .foregroundColor(style.colors.fg)
            .clipShape(RoundedRectangle(cornerRadius: 6))
    }
}

extension FAMenuItem {
    /// The tag a row shows: 家人添加 > 新增 (headcount top-up) > reason.
    func tag(in meal: FAMenuMeal?) -> (String, FATagStyle)? {
        if isManual { return (tagText ?? "家人添加", .family) }
        if meal?.adjustment?.addedItemIds.contains(itemId) == true { return ("新增", .added) }
        if let t = tagText { return (t, .reason) }
        return nil
    }
}

struct FAAvatar: View {
    let text: String
    var size: CGFloat = 36
    var filled = false

    var body: some View {
        Text(text)
            .font(.system(size: size * 0.42, weight: .bold))
            .foregroundColor(filled ? .white : FAColor.coralInk)
            .frame(width: size, height: size)
            .background(filled ? FAColor.accent : FAColor.accentSoft)
            .clipShape(Circle())
            .accessibilityHidden(true)
    }
}

/// Heart with a like count. One like per person; tap again to take it back.
struct FALikeButton: View {
    let count: Int
    let liked: Bool
    var name: String = ""
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 4) {
                Image(systemName: liked ? "heart.fill" : "heart")
                    .font(.system(size: 15, weight: .semibold))
                // Keep the space for the count so hearts line up across rows.
                Text(count > 0 ? "\(count)" : " ").font(.system(size: 13, weight: .semibold)).monospacedDigit()
                    .frame(minWidth: 14, alignment: .leading)
            }
            .foregroundColor(liked ? FAColor.accent : FAColor.ink3)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("喜欢\(name)\(liked ? "，我已喜欢，再点取消" : "")，\(count) 人喜欢")
    }
}

/// Two-tab switch used for 本周 / 下周 and 工作日 / 周末.
struct FASegmented<T: Hashable>: View {
    struct Option { let value: T; let title: String; var subtitle: String? = nil }
    let options: [Option]
    @Binding var selection: T

    var body: some View {
        HStack(spacing: 4) {
            ForEach(options, id: \.value) { opt in
                let on = opt.value == selection
                Button {
                    selection = opt.value
                } label: {
                    VStack(spacing: 1) {
                        Text(opt.title).font(.system(size: 15, weight: .bold))
                        if let sub = opt.subtitle { Text(sub).font(.system(size: 11)) }
                    }
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .foregroundColor(on ? FAColor.ink : FAColor.ink2)
                    .background(on ? Color.white : Color.clear)
                    .clipShape(RoundedRectangle(cornerRadius: 11))
                    .shadow(color: on ? FAColor.ink.opacity(0.12) : .clear, radius: 1.5, y: 1)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? [.isSelected] : [])
            }
        }
        .padding(4)
        .background(FAColor.track)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }
}

/// Seven-day strip. Past days are dimmed, the selected day filled with the accent.
struct FADayStrip: View {
    let days: [String]
    @Binding var selected: String

    var body: some View {
        HStack(spacing: 6) {
            ForEach(days, id: \.self) { day in
                let on = day == selected
                let past = FACalendar.isPast(day)
                Button {
                    selected = day
                } label: {
                    VStack(spacing: 1) {
                        Text(FACalendar.weekdayLabel(day)).font(.system(size: 11))
                        Text(FACalendar.dayOfMonth(day)).font(.system(size: 16, weight: .bold))
                    }
                    .frame(maxWidth: .infinity, minHeight: 56)
                    .foregroundColor(on ? .white : past ? FAColor.ink3 : FAColor.ink)
                    .background(on ? FAColor.accent : past ? FAColor.divider : Color.white)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(FACalendar.weekdayLabel(day)) \(FACalendar.monthDay(day))\(past ? "，已过去" : "")")
                .accessibilityAddTraits(on ? [.isSelected] : [])
            }
        }
    }
}

/// Wrapping row of selectable chips (菜系, 称呼, 年龄段).
struct FAChipGrid: View {
    let items: [String]
    let isOn: (String) -> Bool
    let toggle: (String) -> Void
    var minWidth: CGFloat = 92

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: minWidth), spacing: 8)], spacing: 8) {
            ForEach(items, id: \.self) { item in
                let on = isOn(item)
                Button { toggle(item) } label: {
                    Text(item)
                        .font(.system(size: 14, weight: on ? .bold : .regular))
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .foregroundColor(on ? FAColor.coralInk : FAColor.ink)
                        .background(on ? FAColor.accentSoft : Color.white)
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(on ? FAColor.accent : FAColor.border, lineWidth: 1.5))
                        .clipShape(RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? [.isSelected] : [])
            }
        }
    }
}

struct FAPrimaryButtonStyle: ButtonStyle {
    var enabled = true
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 16, weight: .bold))
            .frame(maxWidth: .infinity, minHeight: 50)
            .foregroundColor(.white)
            .background(enabled ? FAColor.accent : FAColor.accent.opacity(0.4))
            .clipShape(RoundedRectangle(cornerRadius: 14))
            .opacity(configuration.isPressed ? 0.85 : 1)
    }
}

struct FASecondaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 15, weight: .semibold))
            .frame(maxWidth: .infinity, minHeight: 48)
            .foregroundColor(FAColor.ink)
            .background(Color.white)
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(FAColor.border, lineWidth: 1.5))
            .clipShape(RoundedRectangle(cornerRadius: 14))
            .opacity(configuration.isPressed ? 0.85 : 1)
    }
}

extension View {
    /// White rounded card with the mockups' soft shadow.
    func faCard(padding: CGFloat = 14) -> some View {
        self.padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.white)
            .clipShape(RoundedRectangle(cornerRadius: 16))
            .shadow(color: FAColor.ink.opacity(0.08), radius: 3, y: 1)
    }

    /// Bottom toast with an optional action ("撤销").
    func faToast(_ toast: Binding<FAToastState?>) -> some View {
        overlay(alignment: .bottom) {
            if let t = toast.wrappedValue {
                HStack(spacing: 12) {
                    Text(t.text).font(.system(size: 14)).foregroundColor(.white)
                    Spacer(minLength: 0)
                    if let title = t.actionTitle, let action = t.action {
                        Button(title) {
                            toast.wrappedValue = nil
                            action()
                        }
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(Color(hex: 0xFFC9B8))
                        .frame(minHeight: 44)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .frame(maxWidth: 520, minHeight: 44)
                .background(FAColor.ink.opacity(0.94))
                .clipShape(RoundedRectangle(cornerRadius: 14))
                .padding(.horizontal, 16)
                .padding(.bottom, 12)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .task(id: t.id) {
                    try? await Task.sleep(nanoseconds: 6_000_000_000)
                    if toast.wrappedValue?.id == t.id { withAnimation { toast.wrappedValue = nil } }
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isStaticText)
            }
        }
        .animation(.easeInOut(duration: 0.2), value: toast.wrappedValue?.id)
    }
}

struct FAToastState: Identifiable {
    let id = UUID()
    let text: String
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil
}

/// Section heading used inside cards.
struct FASectionTitle: View {
    let text: String
    var trailing: String? = nil
    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(text).font(.system(size: 15, weight: .bold)).foregroundColor(FAColor.ink)
            if let trailing { Text(trailing).font(.system(size: 12)).foregroundColor(FAColor.ink3) }
            Spacer()
        }
    }
}

/// Note box with a soft background (rules and hints in the mockups).
struct FANote: View {
    let text: String
    var bg: Color = FAColor.track
    var body: some View {
        Text(text)
            .font(.system(size: 12))
            .foregroundColor(FAColor.ink2)
            .lineSpacing(3)
            .fixedSize(horizontal: false, vertical: true)
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(bg)
            .clipShape(RoundedRectangle(cornerRadius: 12))
    }
}
