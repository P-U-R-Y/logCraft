"""
릴리스 도우미. CI 와 릴리스 워크플로가 쓰고, 손으로도 돌릴 수 있다 (Python 3.9+, 표준 라이브러리만).

  python scripts/release.py version            pom.xml 의 버전
  python scripts/release.py check [태그]        CHANGELOG 에 그 버전 항목이 있는지 (태그를 주면 태그와 pom 버전이 같은지도)
  python scripts/release.py notes [버전]        CHANGELOG 에서 그 버전 항목만 꺼내 릴리스 노트로
  python scripts/release.py package [폴더]      target/logcraft.jar 로 받아서 바로 쓰는 zip 과 SHA256SUMS.txt 를 만든다

zip 안 (logcraft-<버전>/):
  logcraft.jar, run.bat, run.sh, config/application.yml, README.md, CHANGELOG.md, LICENSE, docs/gitmessage.txt
  실행 스크립트는 소스(pom.xml) 없이 logcraft.jar 만 있으면 빌드하지 않고 바로 실행한다. 필요한 것은 Java 17 이상(JRE 도 됨).
"""
from __future__ import annotations

import hashlib
import re
import sys
import zipfile
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")

ROOT = Path(__file__).resolve().parent.parent
FILES = ["run.bat", "run.sh", "config/application.yml", "README.md", "CHANGELOG.md", "LICENSE", "docs/gitmessage.txt"]


def version() -> str:
    pom = (ROOT / "pom.xml").read_text(encoding="utf-8")
    # <parent> 안의 Spring Boot 버전이 아니라 이 프로젝트의 버전 (artifactId logcraft 바로 뒤)
    m = re.search(r"<artifactId>logcraft</artifactId>\s*<version>([^<]+)</version>", pom)
    if not m:
        raise SystemExit("pom.xml 에서 logcraft 버전을 찾지 못했습니다")
    return m.group(1).strip()


def notes(ver: str) -> str:
    text = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    m = re.search(r"^## \[" + re.escape(ver) + r"\][^\n]*\n(.*?)(?=^## \[|\Z)", text, re.S | re.M)
    if not m or not m.group(1).strip():
        raise SystemExit(f"CHANGELOG.md 에 [{ver}] 항목이 없습니다. 릴리스하기 전에 변경 내용을 적어 주세요")
    title = re.search(r"^## \[" + re.escape(ver) + r"\][^\n]*?—\s*(.+)$", text, re.M)
    head = f"## logCraft {ver}" + (f" — {title.group(1).strip()}" if title else "")
    return head + "\n\n" + m.group(1).strip() + "\n\n---\n" \
        "받는 법: 아래 `logcraft-" + ver + ".zip` 을 풀고 Windows 는 `run.bat`, macOS·Linux 는 `./run.sh` (Java 17 이상).\n" \
        "데이터는 사용자 폴더의 `.logcraft` 에 그대로 있으므로 새 버전 폴더에서 실행해도 이어서 씁니다.\n"


def check(tag: str | None) -> None:
    ver = version()
    if tag is not None and tag.removeprefix("refs/tags/").removeprefix("v") != ver:
        raise SystemExit(f"태그 {tag} 와 pom.xml 버전 {ver} 가 다릅니다")
    notes(ver)
    print(f"OK {ver}")


def package(out: Path) -> Path:
    ver = version()
    jar = ROOT / "target" / "logcraft.jar"
    if not jar.exists():
        raise SystemExit("target/logcraft.jar 가 없습니다. 먼저 ./mvnw -B -ntp package")
    out.mkdir(parents=True, exist_ok=True)
    name = f"logcraft-{ver}"
    zpath = out / f"{name}.zip"
    with zipfile.ZipFile(zpath, "w", zipfile.ZIP_DEFLATED) as z:
        def add(src: Path, arc: str, executable=False):
            info = zipfile.ZipInfo(f"{name}/{arc}", date_time=(2026, 1, 1, 0, 0, 0))   # 같은 내용이면 같은 zip
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = (0o755 if executable else 0o644) << 16
            z.writestr(info, src.read_bytes())
        add(jar, "logcraft.jar")
        for f in FILES:
            add(ROOT / f, f, executable=f.endswith(".sh"))
    sums = out / "SHA256SUMS.txt"
    sums.write_text(f"{hashlib.sha256(zpath.read_bytes()).hexdigest()}  {zpath.name}\n", encoding="utf-8")
    print(zpath)
    return zpath


def main(argv):
    cmd = argv[1] if len(argv) > 1 else "check"
    if cmd == "version":
        print(version())
    elif cmd == "check":
        check(argv[2] if len(argv) > 2 else None)
    elif cmd == "notes":
        print(notes(argv[2] if len(argv) > 2 else version()), end="")
    elif cmd == "package":
        package(Path(argv[2]) if len(argv) > 2 else ROOT / "target" / "dist")
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
