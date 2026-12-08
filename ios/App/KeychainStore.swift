import Foundation
import Security

/// API keys live in the Keychain only — never UserDefaults, never logs, never source
/// control (non-negotiable rule 6). In-memory fallback keeps unit tests and simulator
/// keychain-less environments functional without weakening production storage.
protocol KeySecretStoring {
    func save(_ value: String, account: String)
    func load(account: String) -> String?
    func delete(account: String)
}

final class KeychainStore: KeySecretStoring, @unchecked Sendable {
    private let service: String
    private let lock = NSLock()
    private var memoryFallback: [String: String] = [:]
    private let useKeychain: Bool

    init(service: String, useKeychain: Bool = true) {
        self.service = service
        self.useKeychain = useKeychain
    }

    func save(_ value: String, account: String) {
        lock.lock(); defer { lock.unlock() }
        guard useKeychain else { memoryFallback[account] = value; return }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
        var add = query
        add[kSecValueData as String] = Data(value.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlock
        let status = SecItemAdd(add as CFDictionary, nil)
        if status != errSecSuccess {
            memoryFallback[account] = value   // keychain unavailable (e.g. restricted env)
        }
    }

    func load(account: String) -> String? {
        lock.lock(); defer { lock.unlock() }
        if let mem = memoryFallback[account] { return mem }
        guard useKeychain else { return nil }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &item) == errSecSuccess,
              let data = item as? Data,
              let value = String(data: data, encoding: .utf8) else { return nil }
        return value
    }

    func delete(account: String) {
        lock.lock(); defer { lock.unlock() }
        memoryFallback[account] = nil
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(query as CFDictionary)
    }
}
