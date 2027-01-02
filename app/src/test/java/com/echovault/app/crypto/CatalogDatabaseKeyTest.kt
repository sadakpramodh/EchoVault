package com.echovault.app.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CatalogDatabaseKeyTest {
    @Test
    fun catalogKeyIsStableAcrossKeysetReloadAndDistinctAcrossKeysets() {
        val crypto = SessionCrypto.generate()
        val serializedKeyset = crypto.serializedKeysetBytes()
        try {
            val reloaded = SessionCrypto.fromSerializedKeyset(serializedKeyset)

            assertArrayEquals(
                crypto.deriveCatalogDatabaseKey(),
                reloaded.deriveCatalogDatabaseKey(),
            )
            assertFalse(
                crypto.deriveCatalogDatabaseKey()
                    .contentEquals(SessionCrypto.generate().deriveCatalogDatabaseKey()),
            )
        } finally {
            serializedKeyset.fill(0)
        }
    }
}
