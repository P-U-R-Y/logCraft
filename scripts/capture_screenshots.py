"""README 용 화면을 데모 모드로 찍는다.

    pip install playwright pillow && python -m playwright install chromium
    ./mvnw -q package -DskipTests
    python scripts/capture_screenshots.py

logCraft 를 --demo 로 직접 띄우고(포트 18081, 실제 기록과 무관), 화면을 docs/images 에 저장한 뒤 끈다.
화면이 바뀌면 이 스크립트만 다시 돌리면 된다.
"""
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "docs" / "images"
JAR = ROOT / "target" / "logcraft.jar"
BASE = "http://127.0.0.1:18081"
VIEWPORT = {"width": 1280, "height": 820}

# (파일 이름, 경로 또는 찾아갈 방법, 설명[, 색 구성])
SHOTS = [
    ("01-assistant", "/", "AI 비서 — 기록을 근거로 대화형 정리"),
    ("02-timeline", "/timeline?resumeValue=%EC%83%81", "타임라인 — 커밋마다 요약·중요도·추천 문장"),
    ("03-work-item", "work:주문 목록 조회 성능 개선", "작업 — 커밋을 묶어 문제/해결/결과로 요약"),
    ("04-questions", "/questions", "보강 질문 — 코드에 없는 수치·배경만 묻기"),
    ("05-document", "doc:프로젝트 회고", "문서 — 근거 작업(W번호)이 붙은 문서"),
    ("06-documents", "/documents#template", "문서 종류 — 직접 정의한 형식 추가"),
    ("07-dark", "/work-items", "어두운 테마 — 시스템 설정을 따름", "dark"),
]
GIF_FRAMES = ["01-assistant", "02-timeline", "03-work-item", "04-questions", "05-document"]


def wait_until_up(timeout=120):
    end = time.time() + timeout
    while time.time() < end:
        try:
            urllib.request.urlopen(BASE + "/api/jobs", timeout=2)
            return
        except urllib.error.HTTPError:
            return  # 401(접근 토큰 필요)도 서버가 떴다는 뜻
        except Exception:
            time.sleep(1)
    raise RuntimeError("logCraft 데모가 뜨지 않았습니다")


def resolve(page, target):
    if target.startswith("/"):
        return BASE + target
    kind, title = target.split(":", 1)
    page.goto(BASE + ("/work-items" if kind == "work" else "/documents"))
    return BASE + page.locator(f"a:has-text('{title}')").first.get_attribute("href")


def main():
    if not JAR.exists():
        sys.exit("먼저 빌드하세요: ./mvnw -q package -DskipTests")
    java = shutil.which("java") or "java"
    app = subprocess.Popen([java, "-Dfile.encoding=UTF-8", "-jar", str(JAR), "--demo", "--app.open-browser=false"],
                           cwd=ROOT, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        wait_until_up()
        OUT.mkdir(parents=True, exist_ok=True)
        with sync_playwright() as p:
            browser = p.chromium.launch()
            pages = {}
            for name, target, _, *scheme in SHOTS:
                color = scheme[0] if scheme else "light"
                if color not in pages:
                    pages[color] = browser.new_page(viewport=VIEWPORT, locale="ko-KR", color_scheme=color)
                    # 접근 토큰: 데모 데이터 폴더의 토큰으로 쿠키를 받는다 (프로그램이 브라우저를 열 때와 같은 방법)
                    token = (Path.home() / ".logcraft-demo" / "access-token").read_text(encoding="utf-8").strip()
                    pages[color].goto(BASE + "/?token=" + token)
                page = pages[color]
                page.goto(resolve(page, target))
                page.wait_for_load_state("networkidle")
                page.wait_for_timeout(400)
                page.screenshot(path=str(OUT / f"{name}.png"))
                print("saved", name)
            browser.close()
        make_gif()
    finally:
        app.terminate()
        app.wait(timeout=30)


def make_gif():
    frames = [Image.open(OUT / f"{n}.png").convert("RGB").resize((960, 615), Image.LANCZOS) for n in GIF_FRAMES]
    pal = [f.quantize(colors=128, method=Image.Quantize.MEDIANCUT) for f in frames]
    pal[0].save(OUT / "flow.gif", save_all=True, append_images=pal[1:], duration=2200, loop=0, optimize=False)
    print("saved flow.gif")


if __name__ == "__main__":
    main()
