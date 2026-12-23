package io.github.slopcommunistcooperative.meowmos.data.service

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SecureTokenStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val stored = context.getSharedPreferences("secure_tokens", Context.MODE_PRIVATE)
    private val key = "token-storage-test"

    @After fun tearDown() = SecureTokenStorage(context).removeToken(key)

    @Test fun savedTokenIsReadBackByANewInstance() {
        SecureTokenStorage(context).saveToken(key, "secret")
        assertEquals("secret", SecureTokenStorage(context).getToken(key))
    }

    @Test fun unreadableTokenIsNotDeleted() {
        val storage = SecureTokenStorage(context)
        storage.saveToken(key, "secret")
        val good = stored.getString(key, null)!!
        // Same shape, but it fails authentication, as when the Keystore cannot decrypt it.
        val bad = good.substringBefore(':') + ":" + good.substringAfter(':').reversed().trimStart('=').let { it + "=".repeat((4 - it.length % 4) % 4) }
        stored.edit { putString(key, bad) }
        assertNull(storage.getToken(key))
        assertEquals(bad, stored.getString(key, null))

        stored.edit { putString(key, good) }
        assertEquals("secret", storage.getToken(key))
    }
}
