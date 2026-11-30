package com.example.predictor.release;

import com.example.predictor.common.AdminAccess;
import com.example.predictor.domain.AppRelease;
import com.example.predictor.domain.AppUser;
import com.example.predictor.notify.AnnouncementService;
import com.example.predictor.repository.AppReleaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Optional;

/**
 * Раздача новых версий приложения. Владелец выкладывает apk прямо из приложения, сервер хранит
 * файл у себя и отдаёт его остальным. Раньше для этого была ссылка на чужой файлообменник —
 * здесь надёжнее: тот же адрес, тот же вход, и приложение может скачать файл само.
 */
@Service
public class ReleaseService {

    private static final Logger log = LoggerFactory.getLogger(ReleaseService.class);

    /** Больше этого apk не бывает: защита от случайной загрузки чего-то не того. */
    private static final long MAX_SIZE = 200L * 1024 * 1024;

    /** Любой apk — это zip, а zip всегда начинается с этих четырёх байт. */
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};

    /**
     * Сведения о последней версии для экрана обновления. sha256 приложение сверяет после
     * скачивания: недокачанный файл Android отвергает тем же «Возникла проблема с файлом
     * приложения», что и чужую подпись, и без суммы эти случаи не различить.
     */
    public record ReleaseDto(boolean available, int versionCode, String versionName, String note,
                             long sizeBytes, Instant publishedAt, String sha256) {

        static ReleaseDto none() {
            return new ReleaseDto(false, 0, "", null, 0, null, null);
        }
    }

    public record PublishResult(int versionCode, String versionName, long sizeBytes, String message) {
    }

    private final AdminAccess admin;
    private final AppReleaseRepository releases;
    private final AnnouncementService announcements;
    private final Path dir;

    public ReleaseService(AdminAccess admin, AppReleaseRepository releases,
                          AnnouncementService announcements,
                          @Value("${app.releases.dir:/app/releases}") String dir) {
        this.admin = admin;
        this.releases = releases;
        this.announcements = announcements;
        this.dir = Path.of(dir);
    }

    @Transactional(readOnly = true)
    public ReleaseDto latest() {
        return releases.findTopByOrderByVersionCodeDesc()
                .map(r -> new ReleaseDto(true, r.getVersionCode(), r.getVersionName(), r.getNote(),
                        r.getSizeBytes(), r.getCreatedAt(), r.getSha256()))
                .orElseGet(ReleaseDto::none);
    }

    /** Файл последней версии. */
    @Transactional(readOnly = true)
    public Path latestFile() {
        AppRelease release = releases.findTopByOrderByVersionCodeDesc()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Новая версия ещё не выложена"));
        Path file = dir.resolve(release.getFileName());
        if (!Files.isReadable(file)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Файл версии потерялся на сервере, выложите его заново");
        }
        return file;
    }

    @Transactional(readOnly = true)
    public String latestFileName() {
        return releases.findTopByOrderByVersionCodeDesc()
                .map(r -> "shaurma-liga-" + r.getVersionName() + ".apk")
                .orElse("shaurma-liga.apk");
    }

    /**
     * Выложить новую версию. Номер версии приложение читает из самого apk, поэтому ошибиться
     * в нём нельзя. Та же версия, выложенная заново, заменяет файл и никого не беспокоит.
     */
    @Transactional
    public PublishResult publish(AppUser user, MultipartFile file, int versionCode,
                                 String versionName, String note, String link, boolean announce) {
        return publish(user, file, versionCode, versionName, note, link, announce, false);
    }

    /**
     * То же, но force=true разрешает выложить сборку с другой подписью. Нужно один раз,
     * когда ключ меняют нарочно: все участники после этого ставят приложение заново.
     */
    @Transactional
    public PublishResult publish(AppUser user, MultipartFile file, int versionCode,
                                 String versionName, String note, String link, boolean announce,
                                 boolean force) {
        admin.require(user);
        if (versionCode <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Непонятный номер версии");
        }
        String name = versionName == null ? "" : versionName.trim();
        if (name.isBlank() || name.length() > 40) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Укажите название версии");
        }
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Файл не выбран");
        }
        if (file.getSize() > MAX_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Файл слишком большой");
        }
        checkApk(file);

        Optional<AppRelease> newer = releases.findTopByOrderByVersionCodeDesc()
                .filter(r -> r.getVersionCode() > versionCode);
        if (newer.isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "На сервере уже лежит версия " + newer.get().getVersionName()
                            + ": поднимите versionCode в сборке");
        }

        String fileName = "shaurma-" + versionCode + ".apk";
        Instant now = Instant.now();

        // Сначала кладём во временный файл и смотрим, что это за сборка. Выложить то,
        // что друзья не смогут поставить, — хуже, чем не выложить вовсе: оповещение уже
        // ушло, а установка падает с невнятным «Возникла проблема с файлом приложения».
        Path temp;
        ApkInfo.Facts facts;
        try {
            Files.createDirectories(dir);
            temp = Files.createTempFile(dir, "upload-", ".apk");
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            facts = ApkInfo.read(temp);
        } catch (IOException e) {
            log.error("Не удалось сохранить apk", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Сервер не смог сохранить файл: " + e.getMessage());
        }

        try {
            checkSignature(facts, versionCode, force);
        } catch (RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }

        try {
            Files.move(temp, dir.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            deleteQuietly(temp);
            log.error("Не удалось положить apk на место", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Сервер не смог сохранить файл: " + e.getMessage());
        }

        String cleanNote = note == null || note.isBlank() ? null
                : note.trim().substring(0, Math.min(note.trim().length(), 400));
        AppRelease release = releases.findByVersionCode(versionCode).orElse(null);
        if (release == null) {
            release = new AppRelease(versionCode, name, cleanNote, fileName, file.getSize(), now,
                    user.getId(), facts.sha256(), facts.fingerprint());
        } else {
            release.replace(name, cleanNote, fileName, file.getSize(), now, user.getId(),
                    facts.sha256(), facts.fingerprint());
        }
        releases.save(release);
        log.info("Выложена версия {} ({}), {} КБ", name, versionCode, file.getSize() / 1024);

        String message = "Версия " + name + " выложена";
        if (announce) {
            AnnouncementService.Result sent = announcements.announceRelease(user, name, cleanNote, link);
            message = message + ". " + sent.message();
        }
        return new PublishResult(versionCode, name, file.getSize(), message);
    }

    /**
     * Подпись сборки: есть ли она вообще и та ли, что у предыдущей версии.
     *
     * Android ставит обновление поверх только при совпадающей подписи. Неподписанная
     * сборка (app-release-unsigned.apk из Gradle) и сборка с новым ключом одинаково
     * падают у друзей, а у того, кто выкладывает, всё хорошо: он ставит из студии.
     */
    private void checkSignature(ApkInfo.Facts facts, int versionCode, boolean force) {
        if (!facts.signed()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Эта сборка не подписана: Android откажется её ставить. Скорее всего "
                            + "выложен app-release-unsigned.apk. Соберите подписанную сборку "
                            + "(Build → Generate Signed App Bundle / APK) или возьмите debug-apk, "
                            + "которым пользовались раньше");
        }
        if (force || facts.fingerprint() == null) {
            return;
        }
        AppRelease previous = releases.findTopByOrderByVersionCodeDesc()
                .filter(r -> r.getVersionCode() != versionCode)
                .orElse(null);
        if (previous == null) {
            return;
        }
        String was = previous.getSignerSha256();
        if (was == null) {
            // Сборки, выложенные до этой проверки, отпечатка не хранят: считаем его на
            // месте, чтобы первая же выкладка после обновления сервера тоже проверялась.
            was = signerOf(dir.resolve(previous.getFileName()));
        }
        if (was != null && !was.equals(facts.fingerprint())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Эта сборка подписана другим ключом, чем версия "
                            + previous.getVersionName()
                            + ". Поверх неё она не поставится: Android покажет «Возникла "
                            + "проблема с файлом приложения». Выложите сборку с прежним ключом "
                            + "или, если ключ сменён нарочно, повторите с force=true — тогда "
                            + "всем придётся удалить приложение и поставить заново");
        }
    }

    /** Отпечаток подписи уже лежащего файла. null — файла нет или подпись не разобрать. */
    private static String signerOf(Path file) {
        try {
            return Files.isReadable(file) ? ApkInfo.read(file).fingerprint() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Не удалось убрать временный файл {}", file, e);
        }
    }

    private static void checkApk(MultipartFile file) {
        byte[] head = new byte[ZIP_MAGIC.length];
        try (InputStream in = file.getInputStream()) {
            if (in.read(head) != head.length) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Файл пустой");
            }
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Файл не читается");
        }
        if (!looksLikeApk(head)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Это не apk: выберите файл сборки приложения");
        }
    }

    /** Любой apk — это zip, поэтому первые четыре байта у него всегда одни и те же. */
    static boolean looksLikeApk(byte[] head) {
        if (head == null || head.length < ZIP_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < ZIP_MAGIC.length; i++) {
            if (head[i] != ZIP_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }
}
