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

    public static Facts read(Path file) throws IOException {
        String fingerprint = v1Fingerprint(file);
        boolean v2 = hasSigningBlock(file);
        return new Facts(fingerprint != null || v2, fingerprint, sha256(file));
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

    /** Подпись v2/v3: ищем магическую строку перед центральным каталогом. */
    private static boolean hasSigningBlock(Path file) throws IOException {
        try (SeekableByteChannel channel = Files.newByteChannel(file)) {
            long size = channel.size();
            // конец центрального каталога ищем в хвосте: комментарий архива до 64 КБ
            int tailSize = (int) Math.min(size, 66_000);
            ByteBuffer tail = ByteBuffer.allocate(tailSize).order(ByteOrder.LITTLE_ENDIAN);
            channel.position(size - tailSize);
            while (tail.hasRemaining() && channel.read(tail) > 0) {
                // читаем хвост целиком
            }
            byte[] bytes = tail.array();
            int eocd = lastIndexOf(bytes, new byte[]{0x50, 0x4B, 0x05, 0x06});
            if (eocd < 0 || eocd + 20 > bytes.length) {
                return false;
            }
            long centralOffset = Integer.toUnsignedLong(
                    ByteBuffer.wrap(bytes, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
            if (centralOffset < 24 || centralOffset > size) {
                return false;
            }
            ByteBuffer magic = ByteBuffer.allocate(24);
            channel.position(centralOffset - 24);
            while (magic.hasRemaining() && channel.read(magic) > 0) {
                // 24 байта перед каталогом: в них попадает магическая строка
            }
            return indexOf(magic.array(), SIGNING_BLOCK_MAGIC) >= 0;
        }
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
