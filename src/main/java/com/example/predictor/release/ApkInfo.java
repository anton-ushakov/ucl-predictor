package com.example.predictor.release;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Что можно узнать про apk, не распаковывая его целиком: подписан ли он и чем.
 *
 * Android ставит обновление поверх прежней установки только если подпись совпадает.
 * Сменился ключ — установка падает с «Возникла проблема с файлом приложения», и то же
 * сообщение показывается на битом файле, так что догадаться нельзя. Поэтому проверяем
 * до того, как сборка уедет друзьям, а не после их жалоб.
 */
public final class ApkInfo {

    /** Блок подписи v2/v3 лежит прямо перед центральным каталогом zip. */
    private static final byte[] SIGNING_BLOCK_MAGIC =
            "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);

    /** Больше этого блок подписи не бывает: защита от мусора в заголовке. */
    private static final long MAX_BLOCK = 16L * 1024 * 1024;

    /**
     * @param signed      подписана хоть как-нибудь: v1, v2 или v3
     * @param fingerprint отпечаток сертификата подписи v1; null — подписи v1 нет и
     *                    сравнить сборки между собой нельзя
     * @param sha256      контрольная сумма всего файла: по ней приложение проверит, что
     *                    скачало файл целиком
     */
    public record Facts(boolean signed, String fingerprint, String sha256) {
    }

    private ApkInfo() {
    }

    /** Номера блоков: схемы подписи v2, v3 и v3.1. */
    private static final int[] SCHEME_IDS = {0x7109871A, 0xF05368C0, 0x1B93AD61};

    public static Facts read(Path file) throws IOException {
        byte[] block = signingBlock(file);
        // Android проверяет сначала v3/v2, поэтому и сравниваем по ней; подпись v1
        // остаётся запасным вариантом для старых сборок.
        String fingerprint = block == null ? null : v2Fingerprint(block);
        boolean v1 = false;
        if (fingerprint == null) {
            fingerprint = v1Fingerprint(file);
            v1 = fingerprint != null;
        }
        return new Facts(block != null || v1, fingerprint, sha256(file));
    }

    /**
     * Первый сертификат первого подписанта из блока подписи v2/v3.
     *
     * Вложенность у обеих схем одинаковая: подписанты → подписант → подписанные данные →
     * сначала дайджесты, следом сертификаты. Именно этот сертификат Android и сверяет,
     * когда решает, ставить ли обновление поверх.
     */
    private static String v2Fingerprint(byte[] block) {
        for (int offset = 0; offset + 12 <= block.length; ) {
            long length = ByteBuffer.wrap(block, offset, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            if (length < 4 || offset + 8 + length > block.length) {
                return null;
            }
            int id = ByteBuffer.wrap(block, offset + 8, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (isScheme(id)) {
                byte[] value = Arrays.copyOfRange(block, offset + 12, (int) (offset + 8 + length));
                byte[] certificate = firstCertificate(value);
                if (certificate != null) {
                    return hash(certificate);
                }
            }
            offset += (int) (8 + length);
        }
        return null;
    }

    private static boolean isScheme(int id) {
        for (int scheme : SCHEME_IDS) {
            if (scheme == id) {
                return true;
            }
        }
        return false;
    }

    private static byte[] firstCertificate(byte[] value) {
        byte[] signers = chunk(value, 0);
        if (signers == null) {
            return null;
        }
        byte[] signer = chunk(signers, 0);
        if (signer == null) {
            return null;
        }
        byte[] signedData = chunk(signer, 0);
        if (signedData == null) {
            return null;
        }
        int afterDigests = skip(signedData, 0);
        byte[] certificates = chunk(signedData, afterDigests);
        return certificates == null ? null : chunk(certificates, 0);
    }

    /** Кусок с длиной впереди: четыре байта длины, дальше данные. */
    private static byte[] chunk(byte[] buffer, int offset) {
        if (offset < 0 || offset + 4 > buffer.length) {
            return null;
        }
        int length = ByteBuffer.wrap(buffer, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (length < 0 || offset + 4 + length > buffer.length) {
            return null;
        }
        return Arrays.copyOfRange(buffer, offset + 4, offset + 4 + length);
    }

    /** Где кончается кусок с длиной впереди. */
    private static int skip(byte[] buffer, int offset) {
        if (offset + 4 > buffer.length) {
            return buffer.length;
        }
        int length = ByteBuffer.wrap(buffer, offset, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        return length < 0 ? buffer.length : offset + 4 + length;
    }

    /**
     * Отпечаток сертификата из META-INF/*.RSA.
     *
     * Подпись v1 — это обычный PKCS#7, и сертификат из него достаёт стандартный разбор.
     * Сборка, подписанная только v2/v3, сюда не попадает: её сертификат лежит в блоке
     * подписи, разбирать который ради одной проверки незачем.
     */
    private static String v1Fingerprint(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().toUpperCase();
                if (!name.startsWith("META-INF/")) {
                    continue;
                }
                if (!name.endsWith(".RSA") && !name.endsWith(".DSA") && !name.endsWith(".EC")) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    Collection<? extends Certificate> certs =
                            CertificateFactory.getInstance("X.509").generateCertificates(in);
                    for (Certificate cert : certs) {
                        return hash(cert.getEncoded());
                    }
                }
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    /**
     * Блок подписи v2/v3: он лежит между содержимым архива и центральным каталогом.
     *
     * Устроен так: длина (8 байт), пары «длина + номер + значение», снова та же длина и
     * магическая строка. Отсюда и читаем — от конца каталога назад. null: блока нет.
     */
    static byte[] signingBlock(Path file) throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(file)) {
            long size = channel.size();
            // конец центрального каталога ищем в хвосте: комментарий архива до 64 КБ
            int tailSize = (int) Math.min(size, 66_000);
            byte[] bytes = read(channel, size - tailSize, tailSize);
            int eocd = lastIndexOf(bytes, new byte[]{0x50, 0x4B, 0x05, 0x06});
            if (eocd < 0 || eocd + 20 > bytes.length) {
                return null;
            }
            long centralOffset = Integer.toUnsignedLong(
                    ByteBuffer.wrap(bytes, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
            if (centralOffset < 24 || centralOffset > size) {
                return null;
            }
            byte[] footer = read(channel, centralOffset - 24, 24);
            if (indexOf(Arrays.copyOfRange(footer, 8, 24), SIGNING_BLOCK_MAGIC) != 0) {
                return null;
            }
            long blockSize = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            long start = centralOffset - blockSize - 8;
            if (start < 0 || blockSize > MAX_BLOCK) {
                return null;
            }
            byte[] header = read(channel, start, 8);
            if (ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getLong() != blockSize) {
                return null;
            }
            return read(channel, start + 8, (int) (centralOffset - 24 - (start + 8)));
        }
    }

    private static byte[] read(SeekableByteChannel channel, long from, int length)
            throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(Math.max(length, 0));
        channel.position(Math.max(from, 0));
        while (buffer.hasRemaining() && channel.read(buffer) > 0) {
            // читаем до конца или до конца файла
        }
        return buffer.array();
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    static int lastIndexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = haystack.length - needle.length; i >= 0; i--) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
