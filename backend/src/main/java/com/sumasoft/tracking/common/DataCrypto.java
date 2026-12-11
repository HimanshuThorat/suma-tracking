package com.sumasoft.tracking.common;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Step 50: encrypts small secrets (bank account numbers) with AES-256-GCM.
 * The key comes from the environment variable SUMA_DATA_KEY (base64 of 32 bytes). The start scripts make it once and keep it in
 * C:\Dev\SumaTracking\private-data\data-key.txt. Back that file up: without it the saved account numbers cannot be read.
 */
public final class DataCrypto {

    private static final SecureRandom RANDOM = new SecureRandom();

    private DataCrypto() {
    }

    public static boolean ready() {
        return key() != null;
    }

    private static byte[] key() {
        String k = System.getenv("SUMA_DATA_KEY");
        if (k == null || k.isBlank()) {
            return null;
        }
        try {
            byte[] b = Base64.getDecoder().decode(k.trim());
            return b.length == 32 ? b : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static String encrypt(String plain) {
        byte[] key = key();
        if (key == null) {
            throw new IllegalStateException("SUMA_DATA_KEY is not set");
        }
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(ct, 0, all, iv.length, ct.length);
            return "v1:" + Base64.getEncoder().encodeToString(all);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt", e);
        }
    }

    public static String decrypt(String stored) {
        byte[] key = key();
        if (key == null || stored == null || !stored.startsWith("v1:")) {
            return null;
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(3));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, all, 0, 12));
            return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }
}
