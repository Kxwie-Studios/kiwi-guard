package dev.kxwie.studios.kiwiguard.utils;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Random;

public class CryptUtils {
    public static int[] generateKeys(Random random, int size, int maxValue) {
        int[] keys = new int[size];
        for(int i = 0; i < size; i++) {
            keys[i] = maxValue == Integer.MAX_VALUE
                    ? random.nextInt() & Integer.MAX_VALUE
                    : random.nextInt(maxValue + 1);
        }

        return keys;
    }

    public static String xor(String str, int key, int[] keys, int dflt) {
        var chars = str.toCharArray();
        for(int i = 0; i < chars.length; i++) {
            int key2 = (keys != null && keys.length > 0) ? keys[i % keys.length] : dflt;

            chars[i] = (char) (chars[i] ^ key2);
            chars[i] = (char) (chars[i] ^ key);
        }

        return new String(chars);
    }

    public static String xor(String string, int key1, int key2) {
        var chars = string.toCharArray();
        for(int i = 0; i < chars.length; i++) {
            chars[i] = (char) (chars[i] ^ key1 ^ key2);
        }

        return new String(chars);
    }

    public static SecretKey getKey() {
        return getKey(new SecureRandom());
    }

    public static SecretKey getKey(Random rng) {
        var raw = new byte[32];
        rng.nextBytes(raw);
        return new SecretKeySpec(raw, "AES");
    }

    public static byte[] getIv() {
        return getIv(new SecureRandom());
    }

    public static byte[] getIv(Random rng) {
        var iv = new byte[16];
        rng.nextBytes(iv);
        return iv;
    }

    public static String encrypt(String str, byte[] key, byte[] iv) {
        return encryptBytes(str.getBytes(StandardCharsets.UTF_8), key, iv);
    }

    public static String encryptChars(String str, byte[] key, byte[] iv) {
        var chars = str.toCharArray();
        var raw = new byte[chars.length * 2];
        for (int i = 0; i < chars.length; i++) {
            raw[i * 2] = (byte) (chars[i] >>> 8);
            raw[i * 2 + 1] = (byte) chars[i];
        }
        return encryptBytes(raw, key, iv);
    }

    private static String encryptBytes(byte[] raw, byte[] key, byte[] iv) {
        try {
            var c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));

            return Base64.getEncoder().encodeToString(c.doFinal(raw));
        } catch (Throwable e) {
            throw new RuntimeException(e);
        }
    }

    public static String decrypt(String str, byte[] key, byte[] iv) {
        try {
            var c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            var bytes = Base64.getDecoder().decode(str);

            return new String(c.doFinal(bytes), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            throw new RuntimeException(e);
        }
    }
}
