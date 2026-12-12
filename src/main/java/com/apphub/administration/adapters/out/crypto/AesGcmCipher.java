package com.apphub.administration.adapters.out.crypto;

import com.apphub.administration.application.port.out.SecretCipherPort;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** AES-256-GCM. Formato: {@code v1:<base64(iv || ciphertext+tag)>}. La clave se deriva con SHA-256 del contenido del fichero. */
public class AesGcmCipher implements SecretCipherPort {
    private static final String PREFIX = "v1:";
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AesGcmCipher(byte[] keyMaterial) {
        if (keyMaterial.length < 16) throw new IllegalArgumentException("ADMIN_SECRET_KEY_FILE debe contener al menos 16 bytes.");
        try {
            this.key = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(keyMaterial), "AES");
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }

    @Override
    public String encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(encrypted, 0, all, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("No se pudo cifrar el secreto.", error);
        }
    }

    @Override
    public String decrypt(String encrypted) {
        if (!encrypted.startsWith(PREFIX)) throw new IllegalStateException("Secreto sin cifrar o con formato desconocido.");
        try {
            byte[] all = Base64.getDecoder().decode(encrypted.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, 12));
            return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            throw new IllegalStateException("No se pudo descifrar el secreto (¿clave distinta?).", error);
        }
    }
}
