import CommonCrypto
import SsaCore
import CryptoKit
import Foundation
import Security

/// The key PBKDF2 derived. Kotlin's `SessionStore` keeps it and hands it back
/// to `encrypt` and `decrypt`; it never sees the key material.
final class GcmSessionKey: NSObject, SessionKey {
    let key: SymmetricKey

    init(_ key: SymmetricKey) {
        self.key = key
    }
}

/// `Crypto` in the iOS shell: CommonCrypto's PBKDF2-HMAC-SHA256, CryptoKit's
/// AES-256-GCM, and Foundation's NFC, which is exactly what store.js asks
/// WebCrypto for. The `store` golden's test vector, made with crypto.subtle
/// in Node, decrypts with this class (Tests/CoreCryptoTests).
public final class CoreCrypto: NSObject, Crypto {

    /// The Keychain item that holds the device key: a session started without
    /// a PIN is encrypted under it instead of a PBKDF2 key (see `SessionStore`).
    public static let deviceKeyService = "org.ssa.assistant.session"
    public static let deviceKeyAccount = "device-key.v1"

    /// A background save then does not depend on the Keychain being readable
    /// at that moment; the key material never leaves this process once loaded.
    private var cachedDeviceKey: SymmetricKey?

    public override init() {
        super.init()
    }

    public func randomBytes(size: Int32) -> KotlinByteArray {
        var generator = SystemRandomNumberGenerator()
        let bytes = (0 ..< Int(size)).map { _ in UInt8.random(in: .min ... .max, using: &generator) }
        return KotlinByteArray(Data(bytes))
    }

    public func deriveKey(pin: String, salt: KotlinByteArray, iterations: Int32) -> SessionKey {
        // WebCrypto derives from the UTF-8 bytes of String(pin).normalize('NFC').
        let password = Array(pin.precomposedStringWithCanonicalMapping.utf8)
        let saltBytes = salt.data()
        var derived = [UInt8](repeating: 0, count: 32)
        let status = password.withUnsafeBytes { passwordBuffer in
            saltBytes.withUnsafeBytes { saltBuffer in
                CCKeyDerivationPBKDF(
                    CCPBKDFAlgorithm(kCCPBKDF2),
                    passwordBuffer.bindMemory(to: Int8.self).baseAddress,
                    password.count,
                    saltBuffer.bindMemory(to: UInt8.self).baseAddress,
                    saltBytes.count,
                    CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                    UInt32(iterations),
                    &derived,
                    derived.count
                )
            }
        }
        precondition(status == kCCSuccess, "PBKDF2 failed with status \(status)")
        return GcmSessionKey(SymmetricKey(data: Data(derived)))
    }

    /// The tag is appended to the ciphertext, as WebCrypto returns it.
    public func encrypt(key: SessionKey, iv: KotlinByteArray, plaintext: KotlinByteArray) -> KotlinByteArray {
        let sessionKey = key as! GcmSessionKey
        return seal(plaintext.data(), using: sessionKey.key, iv: iv.data())!
    }

    /// Nil for the wrong key or changed bytes. Kotlin's `Crypto.decrypt` returns
    /// nil too: a Swift method cannot throw a Kotlin exception across the
    /// Objective-C boundary.
    public func decrypt(key: SessionKey, iv: KotlinByteArray, ciphertext: KotlinByteArray) -> KotlinByteArray? {
        let sessionKey = key as! GcmSessionKey
        return open(ciphertext.data(), using: sessionKey.key, iv: iv.data())
    }

    // -- the device key -----------------------------------------------------------

    /// Whether a Keychain-backed device key exists or can be made. Setup asks
    /// this once, before any session exists.
    public func deviceKeyAvailable() -> Bool {
        loadOrCreateDeviceKey() != nil
    }

    /// AES-256-GCM under the device key, with the caller's IV (from
    /// `SecureRandom`, exactly as on the PIN path). Nil when there is no key.
    public func encryptWithDeviceKey(iv: KotlinByteArray, plaintext: KotlinByteArray) -> KotlinByteArray? {
        guard let key = loadOrCreateDeviceKey() else { return nil }
        return seal(plaintext.data(), using: key, iv: iv.data())
    }

    /// The inverse of `encryptWithDeviceKey`. Nil for changed bytes or no key.
    public func decryptWithDeviceKey(iv: KotlinByteArray, ciphertext: KotlinByteArray) -> KotlinByteArray? {
        guard let key = loadOrCreateDeviceKey() else { return nil }
        return open(ciphertext.data(), using: key, iv: iv.data())
    }

    /// Delete the Keychain item. Only Erase does this; discarding a session
    /// leaves the key for the next one.
    public func forgetDeviceKey() {
        cachedDeviceKey = nil
        SecItemDelete(keychainQuery() as CFDictionary)
    }

    /// The Keychain item, created on first use. `ThisDeviceOnly` and not
    /// synchronizable: it never appears in iCloud Keychain or a backup, so the
    /// file it protects cannot be opened on another device.
    private func loadOrCreateDeviceKey() -> SymmetricKey? {
        if let cached = cachedDeviceKey { return cached }

        var query = keychainQuery()
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data {
            let key = SymmetricKey(data: data)
            cachedDeviceKey = key
            return key
        }
        if status != errSecItemNotFound { return nil }

        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { return nil }
        let data = Data(bytes)

        var add = keychainQuery()
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        add[kSecAttrSynchronizable as String] = kCFBooleanFalse
        guard SecItemAdd(add as CFDictionary, nil) == errSecSuccess else { return nil }

        let key = SymmetricKey(data: data)
        cachedDeviceKey = key
        return key
    }

    private func keychainQuery() -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: CoreCrypto.deviceKeyService,
            kSecAttrAccount as String: CoreCrypto.deviceKeyAccount,
        ]
    }

    /// AES-GCM seal shared by the PIN path and the device key: the tag is
    /// appended to the ciphertext, as WebCrypto returns it.
    private func seal(_ plaintext: Data, using key: SymmetricKey, iv: Data) -> KotlinByteArray? {
        guard let nonce = try? AES.GCM.Nonce(data: iv),
              let sealed = try? AES.GCM.seal(plaintext, using: key, nonce: nonce) else { return nil }
        return KotlinByteArray(sealed.ciphertext + sealed.tag)
    }

    /// The inverse of `seal`: nil for the wrong key or changed bytes.
    private func open(_ bytes: Data, using key: SymmetricKey, iv: Data) -> KotlinByteArray? {
        guard bytes.count >= 16,
              let nonce = try? AES.GCM.Nonce(data: iv),
              let box = try? AES.GCM.SealedBox(
                  nonce: nonce,
                  ciphertext: bytes.dropLast(16),
                  tag: bytes.suffix(16)
              ),
              let plain = try? AES.GCM.open(box, using: key) else { return nil }
        return KotlinByteArray(plain)
    }
}

// The Kotlin/Native framework has no Data bridge of its own.
extension KotlinByteArray {
    convenience init(_ data: Data) {
        self.init(size: Int32(data.count))
        for (index, byte) in data.enumerated() {
            set(index: Int32(index), value: Int8(bitPattern: byte))
        }
    }

    func data() -> Data {
        var out = Data(capacity: Int(size))
        for index in 0 ..< Int(size) {
            out.append(UInt8(bitPattern: get(index: Int32(index))))
        }
        return out
    }
}
