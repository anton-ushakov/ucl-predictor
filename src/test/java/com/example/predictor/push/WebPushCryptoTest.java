package com.example.predictor.push;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * Шифрование проверено и снаружи — расшифровкой библиотекой http_ece (Python), как это
 * делает браузер. Здесь — то, что легко сломать правкой: формат ключей, заголовок, подпись.
 */
class WebPushCryptoTest {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    @Test
    void rawKeyRoundTrips() throws Exception {
        KeyPair pair = WebPushCrypto.newPair();
        byte[] raw = WebPushCrypto.raw((ECPublicKey) pair.getPublic());
        assertEquals(65, raw.length);
        assertEquals(4, raw[0]);
        assertArrayEquals(raw, WebPushCrypto.raw(WebPushCrypto.publicFromRaw(raw)));
    }

    @Test
    void encryptedBodyHasTheHeaderBrowsersExpect() throws Exception {
        KeyPair browser = WebPushCrypto.newPair();
        String p256dh = B64.encodeToString(WebPushCrypto.raw((ECPublicKey) browser.getPublic()));
        String auth = B64.encodeToString(new byte[16]);
        byte[] payload = "{\"title\":\"Гол!\"}".getBytes(StandardCharsets.UTF_8);

        byte[] body = WebPushCrypto.encrypt(payload, p256dh, auth);

        // соль 16 + размер записи 4 + длина ключа 1 + ключ 65, дальше текст+разделитель+метка 16
        assertEquals(16 + 4 + 1 + 65 + payload.length + 1 + 16, body.length);
        assertEquals(4096, ((body[16] & 0xff) << 24) | ((body[17] & 0xff) << 16)
                | ((body[18] & 0xff) << 8) | (body[19] & 0xff));
        assertEquals(65, body[20]);
        assertEquals(4, body[21]);
    }

    @Test
    void vapidTokenIsSignedByServerKey() throws Exception {
        WebPushCrypto.Keys keys = WebPushCrypto.generate();
        String jwt = WebPushCrypto.vapidToken("https://web.push.apple.com", "https://example.ts.net",
                WebPushCrypto.privateKey(keys.privateKey()), 2_000_000_000L);
        String[] parts = jwt.split("\\.");
        assertEquals(3, parts.length);

        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(WebPushCrypto.publicFromRaw(WebPushCrypto.decode(keys.publicKey())));
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(WebPushCrypto.decode(parts[2])));
    }
}
