package com.example.predictor.release;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/**
 * Подпись v2/v3 — та, что лежит не файлом внутри архива, а блоком перед центральным
 * каталогом. Все сборки приложения подписаны именно так, и без разбора этого блока
 * сервер не видел бы смены ключа: как раз того случая, ради которого проверка и нужна.
 */
class ApkSigningBlockTest {

    private static final byte[] MAGIC = "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);

    /** Кусок с длиной впереди — так устроены все вложенности внутри блока. */
    private static byte[] sized(byte[] data) {
        ByteBuffer buffer = ByteBuffer.allocate(4 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(data.length).put(data);
        return buffer.array();
    }

    /** Блок подписи с одним подписантом и одним сертификатом внутри. */
    private static byte[] block(byte[] certificate, int schemeId) {
        byte[] signedData = concat(sized("дайджесты".getBytes(StandardCharsets.UTF_8)),
                sized(sized(certificate)), sized(new byte[0]));
        byte[] signer = concat(sized(signedData), sized("подписи".getBytes(StandardCharsets.UTF_8)),
                sized("ключ".getBytes(StandardCharsets.UTF_8)));
        byte[] value = sized(sized(signer));

        ByteBuffer pair = ByteBuffer.allocate(12 + value.length).order(ByteOrder.LITTLE_ENDIAN);
        pair.putLong(4L + value.length).putInt(schemeId).put(value);

        long size = pair.capacity() + 8 + MAGIC.length;
        ByteBuffer out = ByteBuffer.allocate((int) size + 8).order(ByteOrder.LITTLE_ENDIAN);
        out.putLong(size).put(pair.array()).putLong(size).put(MAGIC);
        return out.array();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    /** Настоящий zip, в который блок вставлен так же, как это делает подписывальщик. */
    private static Path apkWithBlock(byte[] signingBlock) throws IOException {
        Path file = Files.createTempDirectory("apk").resolve("app.apk");
        try (OutputStream out = Files.newOutputStream(file);
             ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zip.write("манифест".repeat(50).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("classes.dex"));
            zip.write("dex".repeat(50).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        if (signingBlock.length == 0) {
            return file;
        }
        byte[] zip = Files.readAllBytes(file);
        int eocd = ApkInfo.lastIndexOf(zip, new byte[]{0x50, 0x4B, 0x05, 0x06});
        int central = ByteBuffer.wrap(zip, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();

        ByteBuffer out = ByteBuffer.allocate(zip.length + signingBlock.length)
                .order(ByteOrder.LITTLE_ENDIAN);
        out.put(zip, 0, central).put(signingBlock).put(zip, central, zip.length - central);
        byte[] result = out.array();
        // каталог сдвинулся на длину блока: иначе архив перестанет читаться
        ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(eocd + signingBlock.length + 16, central + signingBlock.length);
        Files.write(file, result);
        return file;
    }

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    @Test
    void certificateIsTakenFromTheSigningBlock() throws Exception {
        byte[] certificate = "это сертификат".getBytes(StandardCharsets.UTF_8);
        Path file = apkWithBlock(block(certificate, 0x7109871A));
        ApkInfo.Facts facts = ApkInfo.read(file);
        assertTrue(facts.signed());
        assertEquals(sha256(certificate), facts.fingerprint());
    }

    @Test
    void schemeV3IsReadTheSameWay() throws Exception {
        byte[] certificate = "сертификат v3".getBytes(StandardCharsets.UTF_8);
        Path file = apkWithBlock(block(certificate, 0xF05368C0));
        assertEquals(sha256(certificate), ApkInfo.read(file).fingerprint());
    }

    @Test
    void differentKeysGiveDifferentFingerprints() throws Exception {
        Path one = apkWithBlock(block("ключ один".getBytes(StandardCharsets.UTF_8), 0x7109871A));
        Path two = apkWithBlock(block("ключ другой".getBytes(StandardCharsets.UTF_8), 0x7109871A));
        assertNotNull(ApkInfo.read(one).fingerprint());
        assertTrue(!ApkInfo.read(one).fingerprint().equals(ApkInfo.read(two).fingerprint()));
    }

    @Test
    void zipWithoutBlockHasNoFingerprint() throws Exception {
        Path file = apkWithBlock(new byte[0]);
        ApkInfo.Facts facts = ApkInfo.read(file);
        assertNull(facts.fingerprint());
        assertTrue(!facts.signed());
    }

    @Test
    void blockIsFoundInsideARealZip() throws Exception {
        Path file = apkWithBlock(block("c".getBytes(StandardCharsets.UTF_8), 0x7109871A));
        assertNotNull(ApkInfo.signingBlock(file));
        // архив остался читаемым: подписывальщик делает ровно так же
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file.toFile())) {
            assertEquals(2, zip.size());
        }
    }
}
