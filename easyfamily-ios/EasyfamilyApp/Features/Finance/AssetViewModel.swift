import Foundation

@MainActor
final class AssetViewModel: ObservableObject {
    @Published var assets: [AssetItem] = []
    @Published var totalValue: Decimal = 0
    @Published var isLoading: Bool = false
    @Published var error: String?
    @Published private(set) var owner: FinanceOwner = .mine
    @Published private(set) var sharedBy: String?   // 把财务分享给我的人

    func loadSharedBy(token: String) async {
        sharedBy = (try? await APIService.getFinanceRole(token: token))?.sharedByName
    }

    func show(_ owner: FinanceOwner, token: String) async {
        self.owner = owner
        assets = []
        totalValue = 0
        await load(token: token)
    }

    func load(token: String) async {
        let requested = owner
        isLoading = true
        error = nil
        do {
            let response = try await APIService.listAssets(token: token, owner: requested)
            guard requested == owner else { return } // 加载期间切换了
            assets = response.items
            totalValue = response.totalValue
        } catch {
            guard requested == owner else { return }
            self.error = "加载失败：\(error.localizedDescription)"
        }
        isLoading = false
    }

    func create(token: String, name: String, assetType: String, value: Decimal, note: String?) async throws {
        let req = AssetCreateRequest(name: name, assetType: assetType, value: value, note: note?.isEmpty == false ? note : nil)
        _ = try await APIService.createAsset(token: token, req: req)
        await load(token: token)
    }

    func update(token: String, id: Int, name: String, assetType: String, value: Decimal, note: String?) async throws {
        let req = AssetCreateRequest(name: name, assetType: assetType, value: value, note: note?.isEmpty == false ? note : nil)
        _ = try await APIService.updateAsset(token: token, id: id, req: req)
        await load(token: token)
    }

    func delete(token: String, id: Int) async throws {
        try await APIService.deleteAsset(token: token, id: id)
        await load(token: token)
    }
}
