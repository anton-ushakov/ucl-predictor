package com.example.predictor.release;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/**
 * Что сервер понимает про загруженную сборку.
 *
 * Проверка нужна ровно затем, чтобы не выложить друзьям сборку, которую Android
 * откажется ставить: неподписанную или подписанную другим ключом.
 */
class ApkInfoTest {

    /** Минимальный apk: zip с нужными файлами внутри. */
    private static Path apk(Path dir, String name, String... entries) throws IOException {
        Path file = dir.resolve(name);
        try (OutputStream out = Files.newOutputStream(file);
             ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zip.write("манифест".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (String entry : entries) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.write("подпись".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return file;
    }

    @Test
    void unsignedBuildIsSeen() throws IOException {
        Path dir = Files.createTempDirectory("apk");
        ApkInfo.Facts facts = ApkInfo.read(apk(dir, "unsigned.apk"));
        assertFalse(facts.signed());
        assertNull(facts.fingerprint());
        assertNotNull(facts.sha256());
    }

    @Test
    void sameFileGivesSameChecksum() throws IOException {
        Path dir = Files.createTempDirectory("apk");
        Path one = apk(dir, "one.apk");
        byte[] bytes = Files.readAllBytes(one);
        Path copy = dir.resolve("copy.apk");
        Files.write(copy, bytes);
        assertEquals(ApkInfo.read(one).sha256(), ApkInfo.read(copy).sha256());
    }

    @Test
    void differentFilesGiveDifferentChecksums() throws IOException {
        Path dir = Files.createTempDirectory("apk");
        Path one = apk(dir, "one.apk");
        Path two = apk(dir, "two.apk", "META-INF/MANIFEST.MF");
        assertFalse(ApkInfo.read(one).sha256().equals(ApkInfo.read(two).sha256()));
    }

    @Test
    void signingBlockMagicIsFound() {
        byte[] haystack = "хвост APK Sig Block 42 дальше".getBytes(StandardCharsets.UTF_8);
        byte[] needle = "APK Sig Block 42".getBytes(StandardCharsets.US_ASCII);
        assertTrue(ApkInfo.indexOf(haystack, needle) > 0);
        assertEquals(-1, ApkInfo.indexOf("без подписи".getBytes(StandardCharsets.UTF_8), needle));
    }

    @Test
    void lastEndOfCentralDirectoryWins() {
        // в архиве может встретиться байтовая последовательность, похожая на конец
        // каталога: берём последнюю, как это делает и сам zip
        byte[] data = new byte[]{'P', 'K', 5, 6, 0, 'P', 'K', 5, 6};
        assertEquals(5, ApkInfo.lastIndexOf(data, new byte[]{'P', 'K', 5, 6}));
    }
}
