package com.samiya.gallery;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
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

final class Secrets {
    private static final String KEY_ALIAS = "samiya-backup-password";

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("samiya", Context.MODE_PRIVATE);
    }

    static boolean hasPattern(Context context) {
        return prefs(context).contains("pattern");
    }

    static void setPattern(Context context, String pattern) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        if (!prefs(context).edit().putString("salt", encode(salt))
                .putString("pattern", encode(derive(pattern, salt))).commit()) {
            throw new IllegalStateException("Unable to save the volume pattern.");
        }
    }

    static boolean checkPattern(Context context, String pattern) throws Exception {
        var prefs = prefs(context);
        return MessageDigest.isEqual(decode(prefs.getString("pattern", "")),
                derive(pattern, decode(prefs.getString("salt", ""))));
    }

    private static byte[] derive(String pattern, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(pattern.toCharArray(), salt, 210_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        var existing = store.getKey(KEY_ALIAS, null);
        if (existing instanceof SecretKey secret) return secret;
        if (!create) throw new IllegalStateException("Enter the backup password again.");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    static void saveBackup(Context context, String tree, String password) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] plaintext = password.getBytes(StandardCharsets.UTF_8);
        try {
            if (!prefs(context).edit().putString("tree", tree)
                    .putString("password", encode(cipher.doFinal(plaintext)))
                    .putString("iv", encode(cipher.getIV())).commit()) {
                throw new IllegalStateException("Unable to save backup settings.");
            }
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    static char[] backupPassword(Context context) throws Exception {
        var prefs = prefs(context);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false),
                new GCMParameterSpec(128, decode(prefs.getString("iv", ""))));
        byte[] plaintext = cipher.doFinal(decode(prefs.getString("password", "")));
        try {
            return new String(plaintext, StandardCharsets.UTF_8).toCharArray();
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    private static byte[] decode(String value) {
        return Base64.decode(value, Base64.NO_WRAP);
    }
}
