"""
Чем подписаны выложенные сборки и совпадают ли подписи между версиями.

Зачем. Android ставит обновление поверх только если новая сборка подписана тем же
ключом, что и установленная. Подпись сменилась или её нет вовсе — установка падает с
«Возникла проблема с файлом приложения», и по этому сообщению причину не угадать:
так же выглядит и битый файл.

Запуск: python3 tools/apk_podpis.py <папка с apk>
Обычно её достаёт podpis.sh — сами файлы лежат в docker-томе.
"""

import hashlib
import pathlib
import re
import struct
import subprocess
import sys
import zipfile

# Магия блока подписи v2/v3: лежит прямо перед центральным каталогом zip
SIGNING_BLOCK_MAGIC = b"APK Sig Block 42"
V1_SIGNATURE = re.compile(r"^META-INF/.*\.(RSA|DSA|EC)$", re.IGNORECASE)


# Опознавательные номера блоков: схема подписи v2, v3 и v3.1
SCHEME_IDS = (0x7109871A, 0xF05368C0, 0x1B93AD61)


def signing_block(data: bytes):
    """
    Блок подписи v2/v3 — он лежит между содержимым архива и центральным каталогом.

    Устроен так: длина (8 байт), пары «длина + номер + значение», снова длина и
    магическая строка. Отсюда и считаем: от конца каталога назад.
    """
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0:
        return None
    try:
        central_offset = struct.unpack_from("<I", data, eocd + 16)[0]
    except struct.error:
        return None
    if central_offset < 24 or central_offset > len(data):
        return None
    if data[central_offset - 16:central_offset] != SIGNING_BLOCK_MAGIC:
        return None
    size = struct.unpack_from("<Q", data, central_offset - 24)[0]
    start = central_offset - size - 8
    if start < 0 or struct.unpack_from("<Q", data, start)[0] != size:
        return None
    return data[start + 8:central_offset - 24]


def pairs_of(block: bytes):
    """Пары «номер — значение» внутри блока подписи."""
    offset = 0
    while offset + 12 <= len(block):
        length = struct.unpack_from("<Q", block, offset)[0]
        if length < 4 or offset + 8 + length > len(block):
            return
        number = struct.unpack_from("<I", block, offset + 8)[0]
        yield number, block[offset + 12:offset + 8 + length]
        offset += 8 + length


def take(buffer: bytes, offset: int):
    """Кусок с длиной впереди: четыре байта длины, дальше сами данные."""
    if offset + 4 > len(buffer):
        return None, len(buffer)
    length = struct.unpack_from("<I", buffer, offset)[0]
    end = offset + 4 + length
    if end > len(buffer):
        return None, len(buffer)
    return buffer[offset + 4:end], end


def v2_certificate(value: bytes):
    """
    Первый сертификат из блока подписи v2/v3.

    Вложенность одинаковая у обеих схем: подписанты → подписант → подписанные данные →
    дайджесты, затем сертификаты. Нам нужен первый сертификат первого подписанта —
    именно его Android и сверяет при установке поверх.
    """
    signers, _ = take(value, 0)
    if signers is None:
        return None
    signer, _ = take(signers, 0)
    if signer is None:
        return None
    signed_data, _ = take(signer, 0)
    if signed_data is None:
        return None
    _, after_digests = take(signed_data, 0)
    certificates, _ = take(signed_data, after_digests)
    if certificates is None:
        return None
    certificate, _ = take(certificates, 0)
    return certificate


def v2_fingerprint(path: pathlib.Path):
    """Отпечаток сертификата подписи v2/v3: тот же вид, что и у подписи v1."""
    block = signing_block(path.read_bytes())
    if block is None:
        return False, None
    for number, value in pairs_of(block):
        if number not in SCHEME_IDS:
            continue
        certificate = v2_certificate(value)
        if certificate:
            return True, fingerprint_of(certificate)
    return True, None


def fingerprint_of(certificate: bytes) -> str:
    """Отпечаток в том же виде, что печатает openssl: заглавные байты через двоеточие."""
    digest = hashlib.sha256(certificate).hexdigest().upper()
    who = subject_of(certificate)
    until = validity_of(certificate)
    pairs = ":".join(digest[i:i + 2] for i in range(0, len(digest), 2))
    tail = ""
    if who:
        tail += "  [" + who + "]"
    if until:
        tail += "  годен до " + until
    return pairs + tail


def subject_of(certificate: bytes):
    """Кому выдан сертификат. «CN=Android Debug» — верная примета сборки из студии."""
    out = openssl(certificate, "-subject")
    if not out:
        return None
    line = out.strip()
    return line.split("=", 1)[1].strip() if "=" in line else None


def validity_of(certificate: bytes):
    """
    До какого числа действует сертификат.

    Отладочный ключ Android Studio раньше выдавался на год. Истёк — студия молча
    создаёт новый, и сборки начинают подписываться другим ключом: поверх прежней
    установки они уже не встанут. Поэтому дату видеть полезно.
    """
    out = openssl(certificate, "-dates")
    if not out:
        return None
    for line in out.splitlines():
        if line.startswith("notAfter="):
            return line.split("=", 1)[1].strip()
    return None


def openssl(certificate: bytes, *flags):
    try:
        return subprocess.run(
            ["openssl", "x509", "-inform", "DER", "-noout", *flags],
            input=certificate, capture_output=True, check=True
        ).stdout.decode("utf-8", "replace")
    except (FileNotFoundError, subprocess.CalledProcessError):
        return None


def v1_fingerprint(path: pathlib.Path):
    """Отпечаток сертификата из META-INF/*.RSA. None — подписи v1 в сборке нет."""
    with zipfile.ZipFile(path) as apk:
        names = [n for n in apk.namelist() if V1_SIGNATURE.match(n)]
        if not names:
            return None, None
        blob = apk.read(names[0])
    try:
        certs = subprocess.run(
            ["openssl", "pkcs7", "-inform", "DER", "-print_certs"],
            input=blob, capture_output=True, check=True).stdout
        out = subprocess.run(
            ["openssl", "x509", "-noout", "-fingerprint", "-sha256", "-subject"],
            input=certs, capture_output=True, check=True).stdout.decode("utf-8", "replace")
    except FileNotFoundError:
        return names[0], "нет openssl — отпечаток не посчитать"
    except subprocess.CalledProcessError as e:
        return names[0], "не разобрать: " + e.stderr.decode("utf-8", "replace").strip()

    fingerprint = ""
    subject = ""
    for line in out.splitlines():
        if line.startswith("sha256 Fingerprint="):
            fingerprint = line.split("=", 1)[1].strip()
        elif line.startswith("subject="):
            subject = line.split("=", 1)[1].strip()
    # «CN=Android Debug» — верная примета сборки из Android Studio
    return names[0], (fingerprint + ("  [" + subject + "]" if subject else ""))


def main(folder: str) -> int:
    files = sorted(pathlib.Path(folder).glob("*.apk"))
    if not files:
        print("В папке нет ни одного apk:", folder)
        return 1

    seen = {}
    for path in files:
        data = path.read_bytes()
        v1_file, v1_print = v1_fingerprint(path)
        v2, v2_print = v2_fingerprint(path)
        print(path.name)
        print("  размер:     %.1f МБ (%d байт)" % (len(data) / 1048576, len(data)))
        print("  sha256:     " + hashlib.sha256(data).hexdigest())
        print("  подпись v1: " + (v1_file if v1_print else "нет"))
        print("  подпись v2/v3: " + ("есть" if v2 else "нет"))
        # сравниваем по той подписи, которая есть: Android проверяет сначала v3/v2
        fingerprint = v2_print or v1_print
        if fingerprint:
            print("  отпечаток:  " + fingerprint)
            seen.setdefault(fingerprint.split("  ")[0], []).append(path.name)
        elif v2:
            print("  отпечаток:  не разобрать блок подписи")
        if not v1_print and not v2:
            print("  ВНИМАНИЕ: сборка не подписана совсем — Android её не поставит")
        print()

    if len(seen) > 1:
        print("Подписи разные! Поверх друг друга такие сборки не ставятся:")
        for fingerprint, names in seen.items():
            print("  " + fingerprint)
            for name in names:
                print("      " + name)
        print()
        print("Либо выложите сборку, подписанную прежним ключом, либо все переустанавливают")
        print("приложение заново: удалить и поставить новое. Прогнозы и вход на сервере,")
        print("так что потерять ничего нельзя.")
    elif len(seen) == 1:
        print("Все сборки подписаны одним ключом — дело не в подписи.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1] if len(sys.argv) > 1 else "."))
