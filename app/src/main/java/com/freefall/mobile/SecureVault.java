package com.freefall.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * On-device encrypted API key vault.
 *
 * Keys are encrypted with an Android Keystore AES/GCM/NoPadding key. When PIN
 * lock is enabled, the ciphertext is wrapped in a second AES/GCM layer whose
 * key is derived from the PIN with PBKDF2WithHmacSHA256 and a random salt.
 * Only encrypted blobs and PIN metadata are stored in SharedPreferences; the
 * plaintext keys and PIN are never logged or persisted in clear text.
 */
public final class SecureVault {
    public static final String KEY_1 = "GEMINI_API_KEY_1";
    public static final String KEY_2 = "GEMINI_API_KEY_2";
    public static final String LOCAL_TOKEN = "LOCAL_AGENT_TOKEN";
    public static final String PROVIDER_API_KEY = "PROVIDER_API_KEY";

    private static final String FILE = "skypilot_secure_vault";
    private static final String PREF_KEY_1 = "enc_gemini_api_key_1";
    private static final String PREF_KEY_2 = "enc_gemini_api_key_2";
    private static final String PREF_KEY_TOKEN = "enc_local_agent_token";
    private static final String PREF_PROVIDER_KEY = "enc_provider_api_key";
    private static final String PREF_PIN_ENABLED = "pin_enabled";
    private static final String PREF_PIN_SALT = "pin_salt";
    private static final String PREF_PIN_VERIFIER = "pin_verifier";

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String ALIAS = "skypilot_vault_aes";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final int SALT_BYTES = 16;
    private static final int PIN_ITERATIONS = 120000;
    private static final int PIN_KEY_BITS = 256;
    private static final String PIN_PREFIX = "p1:";
    private static final int GCM_IV_BYTES = 12;

    private static volatile String cachedPin = null;
    private static volatile String cachedToken = null;

    public static final class VaultLockedException extends Exception {
        public VaultLockedException() {
            super("vault is PIN locked");
        }
    }

    private SecureVault() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private static String prefName(String keyName) {
        if (KEY_1.equals(keyName)) {
            return PREF_KEY_1;
        }
        if (KEY_2.equals(keyName)) {
            return PREF_KEY_2;
        }
        if (LOCAL_TOKEN.equals(keyName)) {
            return PREF_KEY_TOKEN;
        }
        if (PROVIDER_API_KEY.equals(keyName)) {
            return PREF_PROVIDER_KEY;
        }
        throw new IllegalArgumentException("unknown vault key");
    }

    public static boolean hasKey(Context context, String keyName) {
        return prefs(context).contains(prefName(keyName));
    }

    public static boolean hasAnyKey(Context context) {
        return hasKey(context, KEY_1) || hasKey(context, KEY_2);
    }

    /**
     * Returns the local agent bearer token, generating and storing a fresh
     * random 32-byte token the first time. Kept out of the optional PIN wrapper
     * so the accessibility service can authenticate loopback calls even when
     * the API-key vault is PIN locked.
     */
    public static synchronized String getOrCreateLocalToken(Context context) {
        if (cachedToken != null && !cachedToken.isEmpty()) {
            return cachedToken;
        }
        try {
            String existing = loadPlain(context, PREF_KEY_TOKEN);
            if (existing != null && !existing.trim().isEmpty()) {
                cachedToken = existing.trim();
                return cachedToken;
            }
        } catch (Exception ignored) {
        }
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        String token = Base64.encodeToString(raw,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        try {
            storePlain(context, PREF_KEY_TOKEN, token);
        } catch (Exception ignored) {
            // Keep the in-memory token usable even if Keystore is unavailable.
        }
        cachedToken = token;
        return token;
    }

    /** Returns the decrypted key, or "" when missing/locked/unreadable. */
    public static String getKey(Context context, String keyName) {
        try {
            String value = loadPlain(context, prefName(keyName));
            return value == null ? "" : value;
        } catch (Exception e) {
            return "";
        }
    }

    public static void saveKey(Context context, String keyName, String value) throws Exception {
        if (value == null || value.trim().isEmpty()) {
            return;
        }
        storePlain(context, prefName(keyName), value.trim());
    }

    public static boolean isPinEnabled(Context context) {
        return prefs(context).getBoolean(PREF_PIN_ENABLED, false);
    }

    public static boolean isUnlocked(Context context) {
        if (!isPinEnabled(context)) {
            return true;
        }
        String pin = cachedPin;
        if (pin == null) {
            return false;
        }
        try {
            return verifyPin(context, pin);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean unlock(Context context, String pin) {
        if (!isPinEnabled(context)) {
            return true;
        }
        if (pin == null || pin.isEmpty()) {
            return false;
        }
        try {
            if (!verifyPin(context, pin)) {
                return false;
            }
            cachedPin = pin;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void lock() {
        cachedPin = null;
    }

    /** Enables PIN lock, migrating any existing keys under the new layer. */
    public static void enablePin(Context context, String pin) throws Exception {
        if (pin == null || pin.isEmpty()) {
            throw new IllegalArgumentException("PIN required");
        }
        if (isPinEnabled(context)) {
            throw new IllegalStateException("PIN already enabled");
        }
        String existing1 = loadPlain(context, PREF_KEY_1);
        String existing2 = loadPlain(context, PREF_KEY_2);
        String existingProvider = loadPlain(context, PREF_PROVIDER_KEY);
        byte[] salt = new byte[SALT_BYTES];
        new SecureRandom().nextBytes(salt);
        byte[] derived = derivePinBytes(pin, salt);
        try {
            prefs(context).edit()
                    .putBoolean(PREF_PIN_ENABLED, true)
                    .putString(PREF_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                    .putString(PREF_PIN_VERIFIER,
                            Base64.encodeToString(sha256(derived), Base64.NO_WRAP))
                    .commit();
            cachedPin = pin;
            if (existing1 != null) {
                storePlain(context, PREF_KEY_1, existing1);
            }
            if (existing2 != null) {
                storePlain(context, PREF_KEY_2, existing2);
            }
            if (existingProvider != null) {
                storePlain(context, PREF_PROVIDER_KEY, existingProvider);
            }
        } finally {
            Arrays.fill(derived, (byte) 0);
        }
    }

    /** Disables PIN lock and rewrites existing keys without the PIN layer. */
    public static void disablePin(Context context) throws Exception {
        if (!isPinEnabled(context)) {
            return;
        }
        if (!isUnlocked(context)) {
            throw new VaultLockedException();
        }
        String existing1 = loadPlain(context, PREF_KEY_1);
        String existing2 = loadPlain(context, PREF_KEY_2);
        String existingProvider = loadPlain(context, PREF_PROVIDER_KEY);
        prefs(context).edit()
                .remove(PREF_PIN_ENABLED)
                .remove(PREF_PIN_SALT)
                .remove(PREF_PIN_VERIFIER)
                .commit();
        cachedPin = null;
        if (existing1 != null) {
            storePlain(context, PREF_KEY_1, existing1);
        }
        if (existing2 != null) {
            storePlain(context, PREF_KEY_2, existing2);
        }
        if (existingProvider != null) {
            storePlain(context, PREF_PROVIDER_KEY, existingProvider);
        }
    }

    public static void clearAll(Context context) {
        prefs(context).edit().clear().commit();
        cachedPin = null;
        cachedToken = null;
    }

    // ------------------------------------------------------------ internals

    private static String loadPlain(Context context, String prefName) throws Exception {
        String stored = prefs(context).getString(prefName, null);
        if (stored == null || stored.isEmpty()) {
            return null;
        }
        String innerBlob = stored;
        boolean pinExempt = PREF_KEY_TOKEN.equals(prefName);
        if (!pinExempt && stored.startsWith(PIN_PREFIX)) {
            if (!isPinEnabled(context)) {
                throw new IllegalStateException("PIN metadata missing");
            }
            String pin = cachedPin;
            if (pin == null) {
                throw new VaultLockedException();
            }
            SecretKey pinKey = derivePinKey(context, pin);
            byte[] wrapped = Base64.decode(stored.substring(PIN_PREFIX.length()), Base64.NO_WRAP);
            byte[] innerBytes = aesGcmDecrypt(pinKey, wrapped);
            innerBlob = new String(innerBytes, StandardCharsets.UTF_8);
        }
        byte[] plain = decryptWithKeystore(innerBlob);
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static void storePlain(Context context, String prefName, String plain) throws Exception {
        String inner = encryptWithKeystore(plain.getBytes(StandardCharsets.UTF_8));
        String toStore;
        boolean pinExempt = PREF_KEY_TOKEN.equals(prefName);
        if (!pinExempt && isPinEnabled(context)) {
            String pin = cachedPin;
            if (pin == null) {
                throw new VaultLockedException();
            }
            SecretKey pinKey = derivePinKey(context, pin);
            String wrapped = aesGcmEncrypt(pinKey, inner.getBytes(StandardCharsets.UTF_8));
            toStore = PIN_PREFIX + wrapped;
        } else {
            toStore = inner;
        }
        boolean committed = prefs(context).edit().putString(prefName, toStore).commit();
        if (!committed) {
            throw new IllegalStateException("could not persist encrypted vault data");
        }
    }

    private static void deleteKeystoreAlias() {
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(ALIAS)) {
                ks.deleteEntry(ALIAS);
            }
        } catch (Exception ignored) {
        }
    }

    private static SecretKey createKeystoreKey(int keySize) throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(keySize)
                .setUserAuthenticationRequired(false)
                .setRandomizedEncryptionRequired(false)
                .build();
        kg.init(spec);
        return kg.generateKey();
    }

    private static SecretKey getOrCreateKeystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            try {
                Key key = ks.getKey(ALIAS, null);
                if (key instanceof SecretKey) {
                    return (SecretKey) key;
                }
            } catch (Exception ignored) {
                // Corrupted/invalidated alias: fall through and regenerate it.
            }
            try {
                ks.deleteEntry(ALIAS);
            } catch (Exception ignored) {
            }
        }
        try {
            return createKeystoreKey(256);
        } catch (Exception first) {
            // Some devices only support 128-bit AES in Keystore; regenerate cleanly.
            deleteKeystoreAlias();
            return createKeystoreKey(128);
        }
    }

    private static String encryptWithKeystore(byte[] plain) throws Exception {
        try {
            return encryptWithKeystoreOnce(plain);
        } catch (Exception first) {
            try {
                // An older alias may require a Keystore-generated IV; keep it
                // readable instead of destroying already-stored vault blobs.
                SecretKey key = getOrCreateKeystoreKey();
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] iv = cipher.getIV();
                if (iv == null || iv.length == 0) {
                    throw first;
                }
                byte[] ciphertext = cipher.doFinal(plain);
                return Base64.encodeToString(pack(iv, ciphertext), Base64.NO_WRAP);
            } catch (Exception second) {
                // If the Keystore alias was corrupted or invalidated, regenerate
                // it and retry encryption once with a fresh random 12-byte IV.
                deleteKeystoreAlias();
                return encryptWithKeystoreOnce(plain);
            }
        }
    }

    private static String encryptWithKeystoreOnce(byte[] plain) throws Exception {
        SecretKey key = getOrCreateKeystoreKey();
        byte[] iv = new byte[GCM_IV_BYTES];
        new SecureRandom().nextBytes(iv);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ciphertext = cipher.doFinal(plain);
        return Base64.encodeToString(pack(iv, ciphertext), Base64.NO_WRAP);
    }

    private static byte[] decryptWithKeystore(String blob) throws Exception {
        byte[] packed = Base64.decode(blob, Base64.NO_WRAP);
        if (packed.length < 2) {
            throw new IllegalArgumentException("invalid vault blob");
        }
        int ivLen = packed[0] & 0xFF;
        if (ivLen <= 0 || ivLen > 32 || packed.length < 1 + ivLen) {
            throw new IllegalArgumentException("invalid vault blob");
        }
        byte[] iv = Arrays.copyOfRange(packed, 1, 1 + ivLen);
        byte[] ciphertext = Arrays.copyOfRange(packed, 1 + ivLen, packed.length);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKeystoreKey(), new GCMParameterSpec(GCM_TAG_BITS, iv));
        try {
            return cipher.doFinal(ciphertext);
        } catch (Exception e) {
            throw new IllegalStateException("vault key was reset after Keystore corruption; re-save API keys");
        }
    }

    private static String aesGcmEncrypt(SecretKey key, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        byte[] iv = new byte[GCM_IV_BYTES];
        new SecureRandom().nextBytes(iv);
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return Base64.encodeToString(pack(iv, cipher.doFinal(plain)), Base64.NO_WRAP);
    }

    private static byte[] aesGcmDecrypt(SecretKey key, byte[] packed) throws Exception {
        if (packed.length < 2) {
            throw new IllegalArgumentException("invalid vault blob");
        }
        int ivLen = packed[0] & 0xFF;
        if (ivLen <= 0 || ivLen > 32 || packed.length < 1 + ivLen) {
            throw new IllegalArgumentException("invalid vault blob");
        }
        byte[] iv = Arrays.copyOfRange(packed, 1, 1 + ivLen);
        byte[] ciphertext = Arrays.copyOfRange(packed, 1 + ivLen, packed.length);
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ciphertext);
    }

    private static byte[] pack(byte[] iv, byte[] ciphertext) {
        byte[] out = new byte[1 + iv.length + ciphertext.length];
        out[0] = (byte) iv.length;
        System.arraycopy(iv, 0, out, 1, iv.length);
        System.arraycopy(ciphertext, 0, out, 1 + iv.length, ciphertext.length);
        return out;
    }

    private static boolean verifyPin(Context context, String pin) throws Exception {
        SharedPreferences sp = prefs(context);
        String saltB64 = sp.getString(PREF_PIN_SALT, null);
        String verifierB64 = sp.getString(PREF_PIN_VERIFIER, null);
        if (saltB64 == null || verifierB64 == null) {
            return false;
        }
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] expected = Base64.decode(verifierB64, Base64.NO_WRAP);
        byte[] derived = derivePinBytes(pin, salt);
        try {
            return MessageDigest.isEqual(expected, sha256(derived));
        } finally {
            Arrays.fill(derived, (byte) 0);
        }
    }

    private static SecretKey derivePinKey(Context context, String pin) throws Exception {
        String saltB64 = prefs(context).getString(PREF_PIN_SALT, null);
        if (saltB64 == null) {
            throw new IllegalStateException("PIN salt missing");
        }
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        return new SecretKeySpec(derivePinBytes(pin, salt), "AES");
    }

    private static byte[] derivePinBytes(String pin, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, PIN_ITERATIONS, PIN_KEY_BITS);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            return factory.generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }
}
