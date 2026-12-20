package com.bravia.remote.adb;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Software RSA-2048 ADB keypair (encrypted at rest via AndroidKeyStore AES-256-GCM).
 * Implements Android libadb's binary RSAPublicKey serialization and raw PKCS#1 v1.5
 * SHA-1 token signing.
 */
public final class AdbKey {
    private static final String KEYSTORE_TYPE = "AndroidKeyStore";
    private static final String WRAP_KEY_ALIAS = "bravia_adb_aes_wrap_v1";
    private static final String FILE_PRIV = "adb_priv.enc";
    private static final String FILE_PUB = "adb_pub.enc";
    private static final int KEY_WORDS = 64; // 2048 / 32

    // ASN.1 DER DigestInfo prefix for SHA-1 (RFC 8017 §9.2)
    private static final byte[] SHA1_DIGEST_INFO = new byte[]{
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private final RSAPrivateKey privateKey;
    private final RSAPublicKey publicKey;
    private final byte[] adbPublicKeyBytes;

    private AdbKey(RSAPrivateKey priv, RSAPublicKey pub) {
        this.privateKey = priv;
        this.publicKey = pub;
        this.adbPublicKeyBytes = encodeAdbPublicKey(pub, "bravia-remote@phone");
    }

    public static synchronized AdbKey loadOrCreate(Context context) throws Exception {
        File dir = context.getApplicationContext().getNoBackupFilesDir();
        File privFile = new File(dir, FILE_PRIV);
        File pubFile = new File(dir, FILE_PUB);

        if (privFile.exists() && pubFile.exists()) {
            try {
                byte[] privDer = decryptFromFile(privFile);
                byte[] pubBytes = decryptFromFile(pubFile);
                ByteBuffer bb = ByteBuffer.wrap(pubBytes).order(ByteOrder.BIG_ENDIAN);
                int modLen = bb.getInt();
                byte[] modBytes = new byte[modLen];
                bb.get(modBytes);
                int expLen = bb.getInt();
                byte[] expBytes = new byte[expLen];
                bb.get(expBytes);

                KeyFactory kf = KeyFactory.getInstance("RSA");
                RSAPrivateKey priv = (RSAPrivateKey) kf.generatePrivate(new PKCS8EncodedKeySpec(privDer));
                RSAPublicKey pub = (RSAPublicKey) kf.generatePublic(new RSAPublicKeySpec(
                        new BigInteger(1, modBytes), new BigInteger(1, expBytes)));
                return new AdbKey(priv, pub);
            } catch (Exception ignored) {
                privFile.delete();
                pubFile.delete();
            }
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();
        RSAPrivateKey priv = (RSAPrivateKey) kp.getPrivate();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();

        byte[] modBytes = pub.getModulus().toByteArray();
        byte[] expBytes = pub.getPublicExponent().toByteArray();
        ByteBuffer bb = ByteBuffer.allocate(8 + modBytes.length + expBytes.length).order(ByteOrder.BIG_ENDIAN);
        bb.putInt(modBytes.length).put(modBytes).putInt(expBytes.length).put(expBytes);

        encryptToFile(privFile, priv.getEncoded());
        encryptToFile(pubFile, bb.array());
        return new AdbKey(priv, pub);
    }

    public byte[] getPublicKeyPayload() {
        return adbPublicKeyBytes;
    }

    /**
     * Signs ADB's 20-byte SHA-1 auth token with raw RSA PKCS#1 v1.5 padding + DigestInfo prefix.
     */
    public byte[] signToken(byte[] token) throws Exception {
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO, 0, digestInfo, 0, SHA1_DIGEST_INFO.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        return cipher.doFinal(digestInfo);
    }

    private static byte[] encodeAdbPublicKey(RSAPublicKey pub, String name) {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32);
        BigInteger r = BigInteger.ONE.shiftLeft(KEY_WORDS * 32);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(4 + 4 + KEY_WORDS * 4 + KEY_WORDS * 4 + 4)
                .order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(KEY_WORDS);
        buf.putInt(n0inv.intValue());

        BigInteger mask = BigInteger.valueOf(0xFFFFFFFFL);
        BigInteger tmp = n;
        for (int i = 0; i < KEY_WORDS; i++) {
            buf.putInt(tmp.and(mask).intValue());
            tmp = tmp.shiftRight(32);
        }
        tmp = rr;
        for (int i = 0; i < KEY_WORDS; i++) {
            buf.putInt(tmp.and(mask).intValue());
            tmp = tmp.shiftRight(32);
        }
        buf.putInt(pub.getPublicExponent().intValue());

        String b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP);
        return (b64 + " " + name + "\0").getBytes(StandardCharsets.UTF_8);
    }

    private static SecretKey getOrCreateWrapKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE_TYPE);
        ks.load(null);
        if (ks.containsAlias(WRAP_KEY_ALIAS)) {
            return (SecretKey) ks.getKey(WRAP_KEY_ALIAS, null);
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_TYPE);
        kg.init(new KeyGenParameterSpec.Builder(
                WRAP_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    private static void encryptToFile(File file, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrapKey());
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plain);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(iv.length);
            fos.write(iv);
            fos.write(ct);
        }
    }

    private static byte[] decryptFromFile(File file) throws Exception {
        byte[] all = readAll(file);
        int ivLen = all[0] & 0xFF;
        byte[] iv = Arrays.copyOfRange(all, 1, 1 + ivLen);
        byte[] ct = Arrays.copyOfRange(all, 1 + ivLen, all.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateWrapKey(), new GCMParameterSpec(128, iv));
        return cipher.doFinal(ct);
    }

    private static byte[] readAll(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }
}
