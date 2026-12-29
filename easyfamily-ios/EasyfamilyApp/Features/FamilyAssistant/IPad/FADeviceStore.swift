import Foundation
import Security

/// This iPad's binding to a family (shared family device). The device token lives in the
/// Keychain; it never expires until the head unbinds the device.
@MainActor
final class FADeviceStore: ObservableObject {
    static let shared = FADeviceStore()
    /// UserDefaults flag: this iPad is used as a personal device instead of the family's.
    static let personalKey = "faPersonalIPad"

    struct Binding: Codable, Equatable {
        let familyId: String
        let familyName: String
        let deviceToken: String
    }

    @Published private(set) var binding: Binding?

    private let service = "com.easyfamily.ios.device"
    private let account = "familyDevice"

    init() {
        binding = load()
    }

    func save(_ b: Binding) {
        guard let data = try? JSONEncoder().encode(b) else { return }
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service,
                                    kSecAttrAccount as String: account]
        SecItemDelete(query as CFDictionary)
        var attrs = query
        attrs[kSecValueData as String] = data
        attrs[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(attrs as CFDictionary, nil)
        binding = b
    }

    func clear() {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service,
                                    kSecAttrAccount as String: account]
        SecItemDelete(query as CFDictionary)
        binding = nil
    }

    private func load() -> Binding? {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service,
                                    kSecAttrAccount as String: account,
                                    kSecReturnData as String: true,
                                    kSecMatchLimit as String: kSecMatchLimitOne]
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(Binding.self, from: data)
    }
}
