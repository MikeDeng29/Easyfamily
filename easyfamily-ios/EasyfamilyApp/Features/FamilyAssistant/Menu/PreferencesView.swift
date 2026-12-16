import SwiftUI

/// 饮食偏好 (board 2): only broad categories, the family city and cuisines. The head edits,
/// everyone else can look. The menu city never switches by itself: when the head's city
/// changes, the head is asked. 忌口 and 过敏 live in each person's own profile.
struct PreferencesView: View {
    let service: FAService
    let familyId: String

    @State private var prefs: FAPreferences?
    @State private var cities: [String] = []
    @State private var showCityPicker = false
    @State private var dismissedSuggestion = false
    @State private var toast: FAToastState?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if let p = prefs {
                    if let s = p.suggestedCity, s != p.city, p.canEdit, !dismissedSuggestion { suggestion(s) }
                    citySection(p)
                    cuisineSection(p)
                    FANote(text: "改了城市以后：已经排好的菜不变；之后生成的菜单按新城市排，家人加的菜都保留。")
                    VStack(alignment: .leading, spacing: 8) {
                        Text("忌口和过敏写在每个人自己的资料里，生成菜单时会避开。")
                            .font(.system(size: 13)).foregroundColor(FAColor.ink2)
                        NavigationLink("去我的资料") { MyDietView(service: service) }
                            .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent)
                    }
                    .faCard()
                    Label("只用来选菜，不记录、不显示家人的位置", systemImage: "lock")
                        .font(.system(size: 12)).foregroundColor(FAColor.ink3)
                } else {
                    ProgressView().frame(maxWidth: .infinity).padding(.top, 60)
                }
            }
            .padding(20)
        }
        .background(FAColor.background)
        .navigationTitle("饮食偏好")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showCityPicker) {
            CityPickerView(cities: $cities, current: prefs?.city) { city in
                Task { await save(city: city, cuisines: prefs?.cuisines ?? []) }
            }
        }
        .faToast($toast)
        .task {
            prefs = try? await service.preferences(familyId)
            cities = (try? await service.cities()) ?? []
        }
    }

    private func suggestion(_ city: String) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("户主最近在\(city)，要把家庭城市改成\(city)吗？").font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.ink)
            HStack(spacing: 10) {
                Button("改成\(city)") { Task { await save(city: city, cuisines: prefs?.cuisines ?? []) } }
                    .buttonStyle(FAPrimaryButtonStyle())
                Button("不用") { dismissedSuggestion = true }.buttonStyle(FASecondaryButtonStyle())
            }
        }
        .padding(14)
        .background(FAColor.amberSoft)
        .clipShape(RoundedRectangle(cornerRadius: 14))
    }

    private func citySection(_ p: FAPreferences) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: "按哪个城市的时令和口味")
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(p.city).font(.system(size: 20, weight: .bold)).foregroundColor(FAColor.ink)
                    Text(p.canEdit ? "家庭城市，可以手动换" : "户主设置，家人可以看").font(.system(size: 12)).foregroundColor(FAColor.ink3)
                }
                Spacer()
                if p.canEdit {
                    Button("换城市") { showCityPicker = true }
                        .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent).frame(minHeight: 44)
                }
            }
            .faCard()
        }
    }

    private func cuisineSection(_ p: FAPreferences) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: "喜欢的菜系", trailing: p.canEdit ? "可多选，最多 5 个" : nil)
            FAChipGrid(items: FAPreferences.allCuisines + p.cuisines.filter { !FAPreferences.allCuisines.contains($0) },
                       isOn: { p.cuisines.contains($0) },
                       toggle: { c in
                           guard p.canEdit else { return }
                           var list = p.cuisines
                           if let i = list.firstIndex(of: c) { list.remove(at: i) } else if list.count < 5 { list.append(c) }
                           else { toast = FAToastState(text: "最多选 5 个"); return }
                           prefs?.cuisines = list
                           Task { await save(city: p.city, cuisines: list) }
                       })
                .disabled(!p.canEdit)
            Text("只选大类。具体哪道菜，家人可以直接在菜单里加。").font(.system(size: 12)).foregroundColor(FAColor.ink3)
        }
    }

    private func save(city: String, cuisines: [String]) async {
        do {
            prefs = try await service.updatePreferences(familyId, city: city, cuisines: cuisines)
            dismissedSuggestion = true
        } catch {
            toast = FAToastState(text: error.faMessage)
            prefs = try? await service.preferences(familyId)
        }
    }
}

/// City list with search; used by 饮食偏好 and the guest menu.
struct CityPickerView: View {
    // Binding, not a value: the sheet closure that builds this view is not re-run when
    // the caller's @State changes (it is not read in the caller's body), so a
    // value captured before the async load finishes would stay empty.
    @Binding var cities: [String]
    let current: String?
    var showLocate = false
    var onLocate: (() -> Void)? = nil
    let onPick: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var query = ""

    var body: some View {
        NavigationStack {
            List {
                if showLocate, let onLocate {
                    Button {
                        onLocate()
                        dismiss()
                    } label: {
                        Label("用当前位置", systemImage: "location").foregroundColor(FAColor.accent)
                    }
                }
                ForEach(cities.filter { query.isEmpty || $0.contains(query) }, id: \.self) { city in
                    Button {
                        onPick(city)
                        dismiss()
                    } label: {
                        HStack {
                            Text(city).foregroundColor(FAColor.ink)
                            Spacer()
                            if city == current { Image(systemName: "checkmark").foregroundColor(FAColor.accent) }
                        }
                    }
                }
            }
            .searchable(text: $query, prompt: "搜索城市")
            .navigationTitle("选择城市")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } } }
        }
    }
}

/// 我的忌口和过敏: personal, used to avoid dishes when generating. Saving for the first time
/// needs a separate consent (health information).
struct MyDietView: View {
    let service: FAService

    @Environment(\.dismiss) private var dismiss
    @State private var avoid: [String] = []
    @State private var allergies: [String] = []
    @State private var consented = false
    @State private var agree = false
    @State private var newAvoid = ""
    @State private var newAllergy = ""
    @State private var loaded = false
    @State private var saving = false
    @State private var error: String?

    private var needsConsent: Bool { !consented && !(avoid + allergies).isEmpty }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                FANote(text: "只写“不吃什么、对什么过敏”，不用写病名。排菜单和换一道时会避开；家里共享的 iPad 上不会显示。")
                tagSection(title: "忌口", hint: "比如：香菜、羊肉", items: $avoid, input: $newAvoid)
                tagSection(title: "过敏", hint: "比如：花生、虾", items: $allergies, input: $newAllergy)
                if needsConsent {
                    Toggle(isOn: $agree) {
                        Text("我同意保存这些信息，只用于排菜单时避开").font(.system(size: 14)).foregroundColor(FAColor.ink)
                    }
                    .tint(FAColor.accent)
                }
                if let error { Text(error).font(.system(size: 13)).foregroundColor(AppPalette.error) }
            }
            .padding(20)
        }
        .background(FAColor.background)
        .safeAreaInset(edge: .bottom) {
            Button(saving ? "正在保存…" : "保存") { Task { await save() } }
                .buttonStyle(FAPrimaryButtonStyle(enabled: loaded && !(needsConsent && !agree)))
                .disabled(!loaded || saving || (needsConsent && !agree))
                .padding(.horizontal, 20).padding(.vertical, 10)
                .background(FAColor.background)
        }
        .navigationTitle("我的忌口和过敏")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if let d = try? await service.myDiet() {
                avoid = d.avoid
                allergies = d.allergies
                consented = d.consented ?? false
            }
            loaded = true
        }
    }

    private func tagSection(title: String, hint: String, items: Binding<[String]>, input: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            FASectionTitle(text: title, trailing: "每项最多 10 个字")
            if !items.wrappedValue.isEmpty {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 8)], spacing: 8) {
                    ForEach(items.wrappedValue, id: \.self) { item in
                        Button {
                            items.wrappedValue.removeAll { $0 == item }
                        } label: {
                            HStack(spacing: 4) {
                                Text(item).lineLimit(1)
                                Image(systemName: "xmark").font(.system(size: 10, weight: .bold))
                            }
                            .font(.system(size: 14))
                            .foregroundColor(FAColor.coralInk)
                            .frame(maxWidth: .infinity, minHeight: 36)
                            .background(FAColor.accentSoft)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("删除\(item)")
                    }
                }
            }
            HStack(spacing: 8) {
                TextField(hint, text: input)
                    .font(.system(size: 15))
                    .padding(.horizontal, 12).frame(minHeight: 44)
                    .background(Color.white)
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(FAColor.border, lineWidth: 1.5))
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                    .onSubmit { add(items, input) }
                Button("添加") { add(items, input) }
                    .font(.system(size: 14, weight: .semibold)).foregroundColor(FAColor.accent).frame(minWidth: 44, minHeight: 44)
            }
        }
    }

    private func add(_ items: Binding<[String]>, _ input: Binding<String>) {
        let v = input.wrappedValue.trimmingCharacters(in: .whitespaces)
        guard !v.isEmpty else { return }
        guard v.count <= 10 else { error = "每项最多 10 个字"; return }
        guard items.wrappedValue.count < 20 else { error = "最多 20 项"; return }
        if !items.wrappedValue.contains(v) { items.wrappedValue.append(v) }
        input.wrappedValue = ""
        error = nil
    }

    private func save() async {
        saving = true
        defer { saving = false }
        add($avoid, $newAvoid)
        add($allergies, $newAllergy)
        do {
            let d = try await service.updateMyDiet(avoid: avoid, allergies: allergies, consent: agree || consented)
            consented = d.consented ?? consented
            dismiss()
        } catch {
            self.error = error.faMessage
        }
    }
}
