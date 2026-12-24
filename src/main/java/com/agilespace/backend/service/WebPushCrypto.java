package com.agilespace.backend.service;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;

/**
 * Criptografia do Web Push só com o JDK: cifra a mensagem para o navegador (RFC 8291, aes128gcm) e assina o pedido com a
 * chave do servidor (VAPID, RFC 8292). O serviço de push (Google, Apple, Mozilla, Microsoft) entrega sem conseguir ler.
 */
final class WebPushCrypto {

    static final int RECORD_SIZE = 4096;
    /** Limite prático do conteúdo antes de cifrar: 4096 menos cabeçalho, marca de fim e etiqueta do GCM. */
    static final int MAX_PLAINTEXT = 3900;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ECParameterSpec P256 = p256();

    private WebPushCrypto() {}

    static byte[] decode(String base64url) {
        String s = base64url == null ? "" : base64url.trim().replace('+', '-').replace('/', '_');
        while (s.endsWith("=")) s = s.substring(0, s.length() - 1);
        return Base64.getUrlDecoder().decode(s);
    }

    static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static byte[] encrypt(byte[] plaintext, byte[] uaPublic, byte[] auth) throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        KeyPair own = g.generateKeyPair();
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        return encrypt(plaintext, uaPublic, auth, (ECPrivateKey) own.getPrivate(), raw((ECPublicKey) own.getPublic()), salt);
    }

    /** Com chave e sal dados: usado pelo exemplo oficial da RFC no teste. */
    static byte[] encrypt(byte[] plaintext, byte[] uaPublic, byte[] auth, ECPrivateKey ownPrivate, byte[] ownPublic, byte[] salt)
            throws GeneralSecurityException {
        if (plaintext.length > MAX_PLAINTEXT) throw new GeneralSecurityException("mensagem grande demais");
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(ownPrivate);
        ka.doPhase(publicKey(uaPublic), true);
        byte[] shared = ka.generateSecret();

        byte[] info = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, ownPublic);
        byte[] ikm = hkdf(auth, shared, info, 32);
        byte[] key = hkdf(salt, ikm, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = hkdf(salt, ikm, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        byte[] sealed = c.doFinal(concat(plaintext, new byte[]{2}));

        return ByteBuffer.allocate(16 + 4 + 1 + ownPublic.length + sealed.length)
                .put(salt).putInt(RECORD_SIZE).put((byte) ownPublic.length).put(ownPublic).put(sealed).array();
    }

    /** Cabeçalho {@code Authorization} do VAPID para um destino ({@code https://host}). */
    static String vapidHeader(String audience, String subject, long expiresAtEpochSecond, ECPrivateKey key, byte[] publicKey)
            throws GeneralSecurityException {
        String header = encode("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String claims = encode(("{\"aud\":\"" + audience + "\",\"exp\":" + expiresAtEpochSecond + ",\"sub\":\"" + subject + "\"}")
                .getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
        s.initSign(key);
        s.update((header + "." + claims).getBytes(StandardCharsets.US_ASCII));
        return "vapid t=" + header + "." + claims + "." + encode(s.sign()) + ", k=" + encode(publicKey);
    }

    static ECPrivateKey privateKey(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 32) throw new InvalidKeyException("chave privada com tamanho errado");
        return (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(new BigInteger(1, raw), P256));
    }

    /** Ponto sem compressão (0x04 + X + Y), conferido na curva. */
    static ECPublicKey publicKey(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 4) throw new InvalidKeyException("chave pública fora do formato");
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(raw, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(raw, 33, 65));
        BigInteger p = ((ECFieldFp) P256.getCurve().getField()).getP();
        BigInteger right = x.pow(3).add(P256.getCurve().getA().multiply(x)).add(P256.getCurve().getB()).mod(p);
        if (x.compareTo(p) >= 0 || y.compareTo(p) >= 0 || !y.multiply(y).mod(p).equals(right)) {
            throw new InvalidKeyException("chave pública fora da curva");
        }
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), P256));
    }

    static byte[] raw(ECPublicKey key) {
        byte[] out = new byte[65];
        out[0] = 4;
        put(key.getW().getAffineX(), out, 1);
        put(key.getW().getAffineY(), out, 33);
        return out;
    }

    private static void put(BigInteger n, byte[] out, int at) {
        byte[] b = n.toByteArray();
        int from = Math.max(0, b.length - 32);
        System.arraycopy(b, from, out, at + 32 - (b.length - from), b.length - from);
    }

    /** HKDF com uma única volta: basta para até 32 bytes, que é tudo o que o Web Push usa. */
    private static byte[] hkdf(byte[] salt, byte[] ikm, byte[] info, int length) throws GeneralSecurityException {
        return Arrays.copyOf(hmac(hmac(salt, ikm), concat(info, new byte[]{1})), length);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        ByteBuffer b = ByteBuffer.allocate(n);
        for (byte[] p : parts) b.put(p);
        return b.array();
    }

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters a = AlgorithmParameters.getInstance("EC");
            a.init(new ECGenParameterSpec("secp256r1"));
            return a.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("JDK sem a curva P-256", e);
        }
    }
}
