package com.example.predictor.push;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;

/**
 * Шифрование веб-оповещений и подпись сервера — на одних средствах JDK, без библиотек.
 *
 * Браузер (Safari на iPhone, Chrome на Android) принимает оповещение, только если:
 * 1) тело зашифровано его ключом по RFC 8291 (aes128gcm) — сервис доставки Apple или
 *    Google содержимого не видит;
 * 2) запрос подписан ключом сервера (VAPID, RFC 8292) — тем, чей открытый ключ браузер
 *    получил при подписке.
 */
public final class WebPushCrypto {

    /** Ключ сервера: открытый — 65 байт «как есть», закрытый — PKCS#8; оба в base64url. */
    public record Keys(String publicKey, String privateKey) {
    }

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Размер записи в заголовке aes128gcm: у нас всегда одна запись. */
    private static final int RECORD_SIZE = 4096;

    private WebPushCrypto() {
    }

    public static Keys generate() throws GeneralSecurityException {
        KeyPair pair = newPair();
        return new Keys(B64.encodeToString(raw((ECPublicKey) pair.getPublic())),
                B64.encodeToString(pair.getPrivate().getEncoded()));
    }

    public static PrivateKey privateKey(String pkcs8) throws GeneralSecurityException {
        return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(decode(pkcs8)));
    }

    /**
     * Шифрует тело оповещения ключами подписки браузера.
     *
     * @param p256dh открытый ключ браузера (base64url, 65 байт)
     * @param auth   секрет подписки (base64url, 16 байт)
     */
    public static byte[] encrypt(byte[] payload, String p256dh, String auth) throws GeneralSecurityException {
        byte[] uaPublic = decode(p256dh);
        byte[] authSecret = decode(auth);

        KeyPair local = newPair();
        byte[] asPublic = raw((ECPublicKey) local.getPublic());
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(local.getPrivate());
        agreement.doPhase(publicFromRaw(uaPublic), true);
        byte[] ecdhSecret = agreement.generateSecret();

        // RFC 8291, раздел 3.4: ключевой материал из общего секрета и секрета подписки
        byte[] prkKey = hmac(authSecret, ecdhSecret);
        byte[] keyInfo = concat("WebPush: info".getBytes(StandardCharsets.US_ASCII), new byte[]{0},
                uaPublic, asPublic, new byte[]{1});
        byte[] ikm = hmac(prkKey, keyInfo);

        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] prk = hmac(salt, ikm);
        byte[] cek = Arrays.copyOf(hmac(prk, concat(
                "Content-Encoding: aes128gcm".getBytes(StandardCharsets.US_ASCII), new byte[]{0, 1})), 16);
        byte[] nonce = Arrays.copyOf(hmac(prk, concat(
                "Content-Encoding: nonce".getBytes(StandardCharsets.US_ASCII), new byte[]{0, 1})), 12);

        // одна запись, она же последняя: разделитель 0x02 после текста
        byte[] plain = concat(payload, new byte[]{2});
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] sealed = cipher.doFinal(plain);

        ByteBuffer header = ByteBuffer.allocate(16 + 4 + 1 + asPublic.length);
        header.put(salt).putInt(RECORD_SIZE).put((byte) asPublic.length).put(asPublic);
        return concat(header.array(), sealed);
    }

    /**
     * Подпись сервера для сервиса доставки (VAPID): JWT на ES256.
     *
     * @param audience адрес сервиса доставки без пути: https://web.push.apple.com
     * @param subject  кто отправляет: адрес сайта или mailto
     */
    public static String vapidToken(String audience, String subject, PrivateKey key, long expiresAtEpochSec)
            throws GeneralSecurityException {
        String header = B64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String claims = B64.encodeToString(("{\"aud\":\"" + audience + "\",\"exp\":" + expiresAtEpochSec
                + ",\"sub\":\"" + subject + "\"}").getBytes(StandardCharsets.UTF_8));
        String unsigned = header + "." + claims;
        // P1363 — подпись сразу как R||S по 32 байта, как требует JWT (не DER)
        Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(key);
        signer.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        return unsigned + "." + B64.encodeToString(signer.sign());
    }

    // ------------------------------------------------------------------ ключи P-256

    static KeyPair newPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        return generator.generateKeyPair();
    }

    /** Открытый ключ в виде 0x04 || X || Y — так его понимают браузеры. */
    static byte[] raw(ECPublicKey key) {
        byte[] out = new byte[65];
        out[0] = 4;
        copy32(key.getW().getAffineX(), out, 1);
        copy32(key.getW().getAffineY(), out, 33);
        return out;
    }

    static ECPublicKey publicFromRaw(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 4) {
            throw new GeneralSecurityException("Ключ браузера не похож на точку P-256");
        }
        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec spec = params.getParameterSpec(ECParameterSpec.class);
        ECPoint point = new ECPoint(new BigInteger(1, Arrays.copyOfRange(raw, 1, 33)),
                new BigInteger(1, Arrays.copyOfRange(raw, 33, 65)));
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, spec));
    }

    private static void copy32(BigInteger value, byte[] out, int at) {
        byte[] bytes = value.toByteArray();
        // toByteArray бывает 33 байта (лишний ноль знака) или короче 32 (ведущие нули)
        int from = Math.max(0, bytes.length - 32);
        int len = bytes.length - from;
        System.arraycopy(bytes, from, out, at + 32 - len, len);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.writeBytes(p);
        }
        return out.toByteArray();
    }

    static byte[] decode(String b64) {
        String s = b64.trim().replace('+', '-').replace('/', '_');
        while (s.endsWith("=")) {
            s = s.substring(0, s.length() - 1);
        }
        return B64D.decode(s);
    }
}
