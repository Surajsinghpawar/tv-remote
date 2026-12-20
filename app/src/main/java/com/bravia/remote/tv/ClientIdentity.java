package com.bravia.remote.tv;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Generates and stores an RSA-2048 client keypair + RFC 5280 self-signed X.509 v3 certificate.
 *
 * Why NOT put the RSA key directly in AndroidKeyStore?
 * Sony Google TV 14 enforces TLS 1.3 only, which requires RSA-PSS CertificateVerify signing.
 * On Android 14-17 (Conscrypt + KeyMint), signing TLS 1.3 RSA-PSS directly with an
 * AndroidKeyStore RSA key fails with OPENSSL_internal:internal error (0x04000044).
 *
 * Instead, we use a software RSA-2048 key (100% compatible with BoringSSL TLS 1.3 RSA-PSS)
 * and encrypt the private key + certificate at rest in noBackupFilesDir using a hardware-backed
 * AndroidKeyStore AES-256-GCM master key.
 */
public final class ClientIdentity {
    private static final String KEYSTORE_TYPE = "AndroidKeyStore";
    private static final String WRAP_KEY_ALIAS = "bravia_remote_aes_wrap_v1";
    private static final String FILE_KEY = "client_key.enc";
    private static final String FILE_CERT = "client_cert.enc";
    private static final String KEY_ALIAS = "bravia_remote_client";

    private static PrivateKey cachedKey;
    private static X509Certificate cachedCert;

    private ClientIdentity() {}

    public static synchronized void ensureExists(Context context) throws Exception {
        if (cachedKey != null && cachedCert != null) return;

        File dir = context.getApplicationContext().getNoBackupFilesDir();
        File keyFile = new File(dir, FILE_KEY);
        File certFile = new File(dir, FILE_CERT);

        if (keyFile.exists() && certFile.exists()) {
            try {
                byte[] keyDer = decryptFromFile(keyFile);
                byte[] certDer = decryptFromFile(certFile);
                PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyDer));
                X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(certDer));
                cachedKey = key;
                cachedCert = cert;
                return;
            } catch (Exception ignored) {
                // Corrupt or invalidated keystore — regenerate cleanly
                keyFile.delete();
                certFile.delete();
            }
        }

        // Generate fresh software RSA-2048 keypair (works cleanly with Conscrypt TLS 1.3 RSA-PSS)
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        byte[] certDer = buildSelfSignedX509Der(kp, "bravia-remote");
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certDer));

        encryptToFile(keyFile, kp.getPrivate().getEncoded());
        encryptToFile(certFile, certDer);

        cachedKey = kp.getPrivate();
        cachedCert = cert;
    }

    public static synchronized void reset(Context context) throws Exception {
        cachedKey = null;
        cachedCert = null;
        File dir = context.getApplicationContext().getNoBackupFilesDir();
        new File(dir, FILE_KEY).delete();
        new File(dir, FILE_CERT).delete();
        ensureExists(context);
    }

    public static synchronized X509Certificate getClientCertificate(Context context) throws Exception {
        ensureExists(context);
        return cachedCert;
    }

    public static SSLContext createSslContext(Context context) throws Exception {
        final PrivateKey privateKey;
        final X509Certificate[] certChain;
        synchronized (ClientIdentity.class) {
            ensureExists(context);
            privateKey = cachedKey;
            certChain = new X509Certificate[]{cachedCert};
        }

        KeyManager km = new X509ExtendedKeyManager() {
            @Override
            public String[] getClientAliases(String keyType, Principal[] issuers) {
                return new String[]{KEY_ALIAS};
            }

            @Override
            public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
                return KEY_ALIAS;
            }

            @Override
            public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
                return KEY_ALIAS;
            }

            @Override
            public String[] getServerAliases(String keyType, Principal[] issuers) {
                return null;
            }

            @Override
            public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
                return null;
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return KEY_ALIAS.equals(alias) ? certChain : null;
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return KEY_ALIAS.equals(alias) ? privateKey : null;
            }
        };

        // Android TV uses a self-signed certificate; trust is anchored by the pairing PIN SHA-256 secret.
        TrustManager tm = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };

        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, new SecureRandom());
        return ctx;
    }

    public static byte[] getModulusBytes(X509Certificate cert) {
        RSAPublicKey rsa = (RSAPublicKey) cert.getPublicKey();
        return unsignedBigEndian(rsa.getModulus());
    }

    public static byte[] getExponentBytes(X509Certificate cert) {
        RSAPublicKey rsa = (RSAPublicKey) cert.getPublicKey();
        return unsignedBigEndian(rsa.getPublicExponent());
    }

    private static byte[] unsignedBigEndian(BigInteger val) {
        byte[] raw = val.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            return Arrays.copyOfRange(raw, 1, raw.length);
        }
        return raw;
    }

    // ---- AndroidKeyStore AES-256-GCM encrypted file storage ----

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

    // ---- Minimal RFC 5280 DER X.509 v3 self-signed certificate builder (zero deps) ----

    private static byte[] buildSelfSignedX509Der(KeyPair kp, String commonName) throws Exception {
        // AlgorithmIdentifier: sha256WithRSAEncryption (1.2.840.113549.1.1.11) + NULL
        byte[] sigAlg = derSeq(
                derOid(new byte[]{0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B}),
                new byte[]{0x05, 0x00});

        // Name: CN=<commonName>
        byte[] name = derSeq(derSet(derSeq(
                derOid(new byte[]{0x55, 0x04, 0x03}),
                derUtf8(commonName))));

        // Validity: 2025-01-01 to 2049-12-31 (UTCTime)
        byte[] validity = derSeq(
                derUtcTime("250101000000Z"),
                derUtcTime("491231235959Z"));

        // Serial number (positive 63-bit random integer)
        byte[] serial = derInt(new BigInteger(63, new SecureRandom()).add(BigInteger.ONE).toByteArray());

        // [0] EXPLICIT INTEGER 2 (X.509 v3)
        byte[] version = derTag((byte) 0xA0, derInt(new byte[]{0x02}));

        byte[] spki = kp.getPublic().getEncoded();

        byte[] tbs = derSeq(version, serial, sigAlg, name, validity, name, spki);

        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(kp.getPrivate());
        signer.update(tbs);
        byte[] sigBytes = signer.sign();

        return derSeq(tbs, sigAlg, derBitString(sigBytes));
    }

    private static byte[] derSeq(byte[]... items) {
        return derTag((byte) 0x30, concat(items));
    }

    private static byte[] derSet(byte[]... items) {
        return derTag((byte) 0x31, concat(items));
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derTag((byte) 0x06, oidBytes);
    }

    private static byte[] derInt(byte[] val) {
        if (val.length == 0) val = new byte[]{0};
        if ((val[0] & 0x80) != 0) {
            return derTag((byte) 0x02, concat(new byte[]{0x00}, val));
        }
        return derTag((byte) 0x02, val);
    }

    private static byte[] derUtf8(String s) {
        return derTag((byte) 0x0C, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derUtcTime(String s) {
        return derTag((byte) 0x17, s.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derBitString(byte[] bits) {
        return derTag((byte) 0x03, concat(new byte[]{0x00}, bits));
    }

    private static byte[] derTag(byte tag, byte[] content) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(tag);
        int len = content.length;
        if (len < 128) {
            bos.write(len);
        } else if (len < 256) {
            bos.write(0x81);
            bos.write(len);
        } else {
            bos.write(0x82);
            bos.write((len >>> 8) & 0xFF);
            bos.write(len & 0xFF);
        }
        bos.write(content, 0, len);
        return bos.toByteArray();
    }

    private static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, out, pos, a.length);
            pos += a.length;
        }
        return out;
    }
}
