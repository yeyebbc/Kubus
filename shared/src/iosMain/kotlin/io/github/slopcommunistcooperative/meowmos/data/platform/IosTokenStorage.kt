package io.github.slopcommunistcooperative.meowmos.data.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSLog
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosTokenStorage(
    private val serviceName: String = "io.github.slopcommunistcooperative.meowmos.tokens",
) : TokenStorage {

    override fun saveToken(accountKey: String, accessToken: String) {
        if (accessToken.isBlank()) {
            removeToken(accountKey)
            return
        }
        val tokenData = checkNotNull((accessToken as NSString).dataUsingEncoding(NSUTF8StringEncoding))
        withQuery(accountKey) { query ->
            withDictionary { values ->
                withRetained(tokenData) { data ->
                    CFDictionaryAddValue(values, kSecValueData, data)
                    CFDictionaryAddValue(values, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                    var status = SecItemUpdate(query, values)
                    if (status == errSecItemNotFound) {
                        CFDictionaryAddValue(query, kSecValueData, data)
                        CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                        status = SecItemAdd(query, null)
                    }
                    check(status == errSecSuccess) {
                        localized("Couldn’t save the access token. Try again.") + " ($status)"
                    }
                }
            }
        }
    }

    override fun getToken(accountKey: String): String? = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = withQuery(accountKey) { query ->
            CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
            SecItemCopyMatching(query, result.ptr)
        }
        if (status == errSecItemNotFound) return null
        if (status != errSecSuccess) {
            NSLog("Kubus Keychain read (%d)", status)
            return null
        }
        val data = CFBridgingRelease(result.value) as? NSData ?: return null
        val size = data.length.toInt()
        if (size == 0) return ""
        val bytes = ByteArray(size)
        val src = data.bytes ?: return null
        bytes.usePinned { pinned ->
            memcpy(pinned.addressOf(0), src, data.length)
        }
        bytes.decodeToString()
    }

    override fun removeToken(accountKey: String) {
        val status = withQuery(accountKey) { SecItemDelete(it) }
        check(status == errSecSuccess || status == errSecItemNotFound) {
            NSLog("Kubus Keychain removal (%d)", status)
            localized("Couldn’t remove the access token. Try again.") + " ($status)"
        }
    }

    private fun <T> withQuery(accountKey: String, block: (CFMutableDictionaryRef) -> T): T =
        withDictionary { dict ->
            CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
            withRetained(serviceName) { CFDictionaryAddValue(dict, kSecAttrService, it) }
            withRetained(accountKey) { CFDictionaryAddValue(dict, kSecAttrAccount, it) }
            block(dict)
        }

    private fun withRetained(value: Any, block: (CFTypeRef) -> Unit) {
        val ref = checkNotNull(CFBridgingRetain(value))
        try { block(ref) } finally { CFRelease(ref) }
    }

    private fun <T> withDictionary(block: (CFMutableDictionaryRef) -> T): T {
        val dict = checkNotNull(CFDictionaryCreateMutable(
            kCFAllocatorDefault, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr,
        ))
        return try { block(dict) } finally { CFRelease(dict) }
    }
}
