package dev.apksim.composeapp

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class KeyWrappingTest {
  @Test fun storageKeyRoundTrip() {
    assumeTrue(Build.FINGERPRINT == "robolectric")
    val alias = "apksim-test-" + java.util.UUID.randomUUID()
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
      .setDigests(KeyProperties.DIGEST_SHA256)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP).build()
    try {
      KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
      fun cipher() = Cipher.getInstance("RSA/ECB/OAEPPadding", "AndroidKeyStoreBCWorkaround")
      val params = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
      val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
      val wrap = cipher()
      wrap.init(Cipher.WRAP_MODE, store.getCertificate(alias).publicKey, params)
      assertEquals("SHA-256", wrap.parameters.getParameterSpec(OAEPParameterSpec::class.java).digestAlgorithm)
      val wrapped = wrap.wrap(key)
      val unwrap = cipher()
      unwrap.init(Cipher.UNWRAP_MODE, store.getKey(alias, null), params)
      assertArrayEquals(key.encoded, unwrap.unwrap(wrapped, "AES", Cipher.SECRET_KEY).encoded)
    } finally {
      store.deleteEntry(alias)
    }
  }

  @Test fun softwareKeysDoNotClaimAttestation() {
    assumeTrue(Build.FINGERPRINT == "robolectric")
    val alias = "apksim-test-" + java.util.UUID.randomUUID()
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    fun builder() = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
    try {
      for (algorithm in listOf("Ed25519", "EC")) {
        val generator = KeyPairGenerator.getInstance(algorithm, "AndroidKeyStore")
        generator.initialize(builder().build())
        val pair = generator.generateKeyPair()
        val publicSpec = java.security.spec.X509EncodedKeySpec(pair.public.encoded)
        val factory = java.security.KeyFactory.getInstance(algorithm, "AndroidKeyStore")
        assertArrayEquals(pair.public.encoded, factory.generatePublic(publicSpec).encoded)
        store.deleteEntry(alias)
        val attested = builder().setAttestationChallenge(byteArrayOf(1)).build()
        generator.initialize(attested)
        assertTrue(runCatching { generator.generateKeyPair() }.exceptionOrNull() is java.security.ProviderException)
        assertTrue(!store.containsAlias(alias))
        val strongBox = builder().setIsStrongBoxBacked(true).build()
        generator.initialize(strongBox)
        assertTrue(runCatching { generator.generateKeyPair() }.exceptionOrNull() is android.security.keystore.StrongBoxUnavailableException)
        assertTrue(!store.containsAlias(alias))
      }
    } finally {
      store.deleteEntry(alias)
    }
  }
}
