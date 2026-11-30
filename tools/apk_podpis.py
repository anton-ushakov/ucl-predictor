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


def has_signing_block(path: pathlib.Path) -> bool:
    """Подпись v2/v3 живёт не в файлах архива, а в блоке перед центральным каталогом."""
    data = path.read_bytes()
    # конец центрального каталога ищем с конца: комментарий архива может быть любым
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0:
        return False
    try:
        central_offset = struct.unpack_from("<I", data, eocd + 16)[0]
    except struct.error:
        return False
    if central_offset < len(SIGNING_BLOCK_MAGIC) + 8:
        return False
    tail = data[central_offset - 24:central_offset]
    return SIGNING_BLOCK_MAGIC in tail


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
        v1_file, fingerprint = v1_fingerprint(path)
        v2 = has_signing_block(path)
        print(path.name)
        print("  размер:     %.1f МБ (%d байт)" % (len(data) / 1048576, len(data)))
        print("  sha256:     " + hashlib.sha256(data).hexdigest())
        if fingerprint:
            print("  подпись v1: " + v1_file)
            print("  отпечаток:  " + fingerprint)
            seen.setdefault(fingerprint.split("  ")[0], []).append(path.name)
        else:
            print("  подпись v1: нет")
        print("  подпись v2/v3: " + ("есть" if v2 else "нет"))
        if not fingerprint and not v2:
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
