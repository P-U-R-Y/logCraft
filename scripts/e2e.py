"""
화면 점검 (E2E): 데모 모드로 프로그램을 띄워 브라우저로 주요 흐름을 끝까지 눌러 본다.

  - 모든 화면, 보안 헤더·화면 파일 캐시, 테마, AI 비서, 작업 일괄 처리·다시 요약, 질문 답하기,
    문서 만들기(English)·옮기기, 설정 저장, 내보내기(로컬 원격 저장소로 실제 push), AI 도구 다시 찾기,
    저장소 입력 검증, 오류 화면, 다른 사이트 요청·Host 검사, 콘솔 오류·500 응답·로그의 ERROR 줄
  - LLM 은 부르지 않는다 (데모 엔진). 데이터는 임시 폴더에만 만들고 끝나면 지운다.

준비:  pip install playwright && python -m playwright install chromium
실행:  ./mvnw -B -ntp package -DskipTests && python scripts/e2e.py
       (이미 띄운 데모에 붙으려면 --base http://127.0.0.1:18081 --export-dir <git clone 한 폴더>)
실패한 항목이 있으면 종료 코드 1.
"""
from __future__ import annotations

import argparse
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

from playwright.sync_api import sync_playwright

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")

ROOT = Path(__file__).resolve().parent.parent


def git(*args, cwd=None):
    return subprocess.run(["git", *args], cwd=cwd, check=True, capture_output=True, text=True).stdout


def prepare_export_repo(tmp: Path):
    """내보내기 대상: 로컬 bare 저장소(원격 역할)와 그 clone. push 까지 실제로 확인할 수 있다"""
    remote = tmp / "remote.git"
    clone = tmp / "export"
    git("init", "-q", "--bare", "-b", "main", str(remote))
    git("clone", "-q", str(remote), str(clone))
    (clone / "README.md").write_text("# export\n", encoding="utf-8")
    git("add", "README.md", cwd=clone)
    git("-c", "user.name=e2e", "-c", "user.email=e2e@example.invalid", "commit", "-q", "-m", "init", cwd=clone)
    git("push", "-q", "origin", "main", cwd=clone)
    return remote, clone


def start_app(jar: Path, tmp: Path, port: int, launcher: Path | None = None):
    log = open(tmp / "app.log", "w", encoding="utf-8")
    args = ["--demo", f"--logcraft.home={tmp / 'demo-home'}", f"--server.port={port}", "--app.open-browser=false"]
    # launcher: 릴리스 zip 의 run.sh 처럼 사용자가 실제로 쓰는 실행 스크립트로 띄운다
    cmd = [str(launcher), *args] if launcher else ["java", "-jar", str(jar), *args]
    proc = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT, cwd=launcher.parent if launcher else None)
    base = f"http://127.0.0.1:{port}"
    deadline = time.time() + 120
    while time.time() < deadline:
        if proc.poll() is not None:
            raise SystemExit("프로그램이 시작하지 못했습니다:\n" + (tmp / "app.log").read_text(encoding="utf-8")[-3000:])
        try:
            with urllib.request.urlopen(base + "/", timeout=2) as r:
                if r.status == 200:
                    return proc, base
        except urllib.error.HTTPError as e:
            if e.code == 401:   # 접근 토큰이 필요하다는 답: 서버는 떴다
                return proc, base
            time.sleep(1)
        except Exception:
            time.sleep(1)
    proc.kill()
    raise SystemExit("120초 안에 시작하지 않았습니다")


def wait_until(fn, timeout=30, every=0.5):
    """조건이 참이 될 때까지 기다린다 (고정 대기 대신: 느린 CI 에서도 흔들리지 않게)"""
    end = time.time() + timeout
    while True:
        try:
            if fn():
                return True
        except Exception:
            pass
        if time.time() > end:
            return False
        time.sleep(every)


def run_checks(base: str, export_dir: Path, remote: Path | None, token: str):
    results, fails = [], 0

    def ok(name, cond, info=""):
        nonlocal fails
        fails += 0 if cond else 1
        results.append(("OK   " if cond else "FAIL ") + name + (" — " + str(info) if info and not cond else ""))

    def step(name, fn):
        """한 단계가 예외로 멈춰도 나머지를 계속 확인한다. 실패하면 그때 화면 주소와 본문 앞부분을 남긴다"""
        try:
            fn()
        except Exception as e:
            try:
                where = pg.url + " | " + re.sub(r"\s+", " ", pg.locator("main").inner_text())[:300]
            except Exception:
                where = ""
            ok(name, False, f"{type(e).__name__}: {str(e).splitlines()[0][:150]} @ {where}")

    with sync_playwright() as p:
        browser = p.chromium.launch()
        # 접근 토큰: 토큰 없는 브라우저는 열 수 없고, 프로그램이 여는 주소(/?token=)로 쿠키를 받는다
        stranger = browser.new_page(locale="ko-KR")
        r = stranger.goto(base + "/backups")
        ok("토큰 없이는 열 수 없음", r.status == 401 and "열 수 없습니다" in stranger.content() and token not in stranger.content(), r.status)
        stranger.close()
        pg = browser.new_page(locale="ko-KR")
        pg.goto(base + "/?token=" + token)
        ok("토큰 주소로 열면 쿠키를 받고 주소에서 토큰이 사라짐", "token=" not in pg.url and pg.locator("nav").count() > 0, pg.url)
        errs, bad = [], []
        # 400·403·404 는 일부러 만드는 오류 화면이라 콘솔 오류에서 뺀다
        pg.on("console", lambda m: errs.append(m.text) if m.type == "error" and not re.search(r"status of (400|403|404)", m.text) else None)
        pg.on("response", lambda r: bad.append((r.status, r.url)) if r.status >= 500 else None)
        pg.on("dialog", lambda d: d.accept())

        pg.set_default_timeout(10_000)

        def jobs_idle():
            return all(j["status"] in ("DONE", "FAILED") for j in pg.request.get(base + "/api/jobs").json())

        # 데모 데이터는 웹 서버가 뜬 뒤에 채워진다: 다 채워질 때까지 기다린다 (느린 CI 에서 빈 화면을 보지 않게)
        def demo_ready():
            st = pg.request.get(base + "/api/status").json()
            return st["items"] >= 4 and st["pending"] == 0 and not st["analyzing"] and jobs_idle()
        ok("데모 데이터 준비", wait_until(demo_ready, 120), pg.request.get(base + "/api/status").text()[:200])

        for path in ["/", "/timeline", "/work-items", "/questions", "/documents", "/usage", "/repos", "/settings",
                     "/documents/1", "/work-items/1", "/export/preview"]:
            r = pg.goto(base + path)
            ok("화면 " + path, r.status == 200, r.status)

        h = pg.goto(base + "/").headers
        ok("보안 헤더", "script-src 'self'" in h.get("content-security-policy", "") and h.get("x-frame-options") == "DENY")
        m = re.search(r"/app-[0-9a-f]+\.css", pg.content())
        ok("해시 붙은 화면 파일", m is not None)
        if m:
            ok("화면 파일 캐시", "max-age" in pg.request.get(base + m.group(0)).headers.get("cache-control", ""))

        def _s0():
            pg.click(".theme-switch button[value=dark]")
            pg.reload()
            ok("테마 저장·유지", wait_until(lambda: pg.evaluate("document.documentElement.dataset.theme") == "dark", 5))
        step("테마 저장·유지", _s0)

        def _pause():
            # 새 브라우저의 첫 클릭: 세션이 처음 만들어지는 순간이라 이동 주소가 달라질 수 있다 (예전에 여기서 404)
            c = browser.new_context(locale="ko-KR")
            n = c.new_page()
            n.goto(base + "/?token=" + token)
            with n.expect_navigation():
                n.click("[data-live-pause] button")
            ok("오늘은 쉬기", n.locator("[data-live-auto]").inner_text().startswith("자동 분석: 오늘은 쉼"), n.url + " " + n.locator("main").inner_text()[:80])
            with n.expect_navigation():
                n.click("[data-live-pause] button")
            ok("지금 다시 시작", "오늘은 쉼" not in n.locator("[data-live-auto]").inner_text() and n.locator("[data-live-pause] button").inner_text() == "오늘은 쉬기")
            c.close()
        step("오늘은 쉬기", _pause)

        def _busy_name():
            # 꾸민 submit 은 실제로 보내지지 않으므로 화면이 넘어가지 않은 채 잠긴 모습을 볼 수 있다
            pg.goto(base + "/timeline")
            before, busy, after = pg.evaluate("""async () => {
                const b = document.querySelector('form[data-busy] button[aria-label]'), look = () => [b.getAttribute('aria-label'), b.textContent];
                const before = look();
                b.form.dispatchEvent(new SubmitEvent('submit', {submitter: b, bubbles: true, cancelable: true}));
                await new Promise((r) => setTimeout(r, 50));
                const busy = look();
                window.dispatchEvent(new PageTransitionEvent('pageshow'));
                return [before, busy, look()];
            }""")
            ok("진행 문구가 읽히고 풀리면 이름이 돌아옴", busy == [None, "분석 중…"] and after == before and "다시 분석" in before[0], [before, busy, after])
        step("진행 문구가 읽히고 풀리면 이름이 돌아옴", _busy_name)

        def _s1():
            pg.goto(base + "/")
            pg.fill("#question", "이번 달 성과 정리해줘")
            pg.keyboard.press("Control+Enter")
            ok("AI 비서 답변", wait_until(lambda: pg.locator(".msg.assistant").count() > 0, 20))
        step("AI 비서 답변", _s1)

        def _s2():
            pg.goto(base + "/work-items")
            pg.locator("input[name=ids]").first.check()
            with pg.expect_navigation():
                pg.click("button[value=confirm]")
            ok("작업 일괄 확정", any("바꿨습니다" in t for t in pg.locator(".flash").all_inner_texts()))
            pg.locator("input[name=ids]").first.check()
            with pg.expect_navigation():
                pg.click("button[value=summarize]")
            # 작업이 줄에 들어가기 전에 '모두 끝남'으로 보일 수 있다: 화면에 완료가 보일 때까지 다시 연다
            def summarized():
                pg.goto(base + "/work-items")
                return jobs_idle() and "완료" in pg.locator("#jobs").inner_text()
            ok("다시 요약", wait_until(summarized, 40, every=1), pg.locator("#jobs").inner_text()[:200])
        step("작업 일괄 확정·다시 요약", _s2)

        def _s3():
            pg.goto(base + "/questions")
            ta = pg.locator("form textarea").first
            ta.fill("CI 실행 3분")
            with pg.expect_navigation():
                ta.press("Control+Enter")
            ok("질문 답하기", len(pg.locator(".flash").all_inner_texts()) > 0)
        step("질문 답하기", _s3)

        def _s4():
            pg.goto(base + "/documents")
            pg.select_option("select[name=lang]", "en")
            with pg.expect_navigation():
                pg.click("form[action='/documents'] button.primary")
            def written():
                pg.goto(base + "/documents")
                return jobs_idle() and "English" in pg.content()
            ok("문서 만들기(English)", wait_until(written, 40, every=1))
        step("문서 만들기(English)", _s4)

        def _s4b():
            pg.goto(base + "/documents/1")
            card = pg.locator("#coverage").inner_text()
            ok("빠진 일 확인", "문서에 있습니다" in card and "커밋" in card and "직접 채울 칸이 1곳" in card, card[:300])
            ref = pg.locator("#doc-body .ref a").first
            ok("근거 번호에서 한 일을 바로 봄", "한 일:" in (ref.get_attribute("title") or "") and re.fullmatch(r"/work-items/\d+", ref.get_attribute("href") or ""), ref.get_attribute("title"))
            pg.context.grant_permissions(["clipboard-read", "clipboard-write"], origin=base)
            shown = pg.locator("#doc-body").inner_text()
            pg.click("[data-copy-clean]")
            wait_until(lambda: pg.locator("[data-copy-clean]").inner_text() == "복사했어요", 5)
            html, text = pg.evaluate("""async () => { const [i] = await navigator.clipboard.read();
                return [await (await i.getType('text/html')).text(), await (await i.getType('text/plain')).text()]; }""")
            ok("제출용으로 복사: 근거 번호는 빼고 서식은 그대로", re.search(r"W\d", shown) and not re.search(r"W\d", html + text)
               and "<h2>" in html and "근거" not in text and "\n" in text, text[:200])
            pg.emulate_media(media="print")
            ok("인쇄에도 근거 번호가 없음", not re.search(r"W\d", pg.locator("#doc-body").inner_text()))
            pg.emulate_media(media="screen")
        step("빠진 일 확인·제출용으로 복사", _s4b)

        def _s5():
            pg.goto(base + "/documents/1")
            pg.select_option("#tr-lang", "ja")
            with pg.expect_navigation():
                pg.click("form[action$='/translate'] button")
            ok("문서 번역본 만들기", wait_until(lambda: jobs_idle() and (pg.reload() or True)
                                         and pg.locator(".job a:has-text('결과 보기')").count() > 0, 30))
        step("문서 번역본 만들기", _s5)

        def _s6():
            pg.goto(base + "/work-items")
            pg.check("[data-check-all]")
            with pg.expect_navigation():
                pg.click("button[value=export-on]")
            pg.goto(base + "/settings#runtime")
            pg.fill("input[name=export-path]", str(export_dir))
            if not pg.is_checked("input[name=export-push]"):
                pg.check("input[name=export-push]")
            with pg.expect_navigation():
                pg.click("#runtime button.primary")
            ok("설정 저장", "저장" in pg.locator(".flash").all_inner_texts()[-1], pg.locator(".flash").all_inner_texts())

            # 문서는 표시한 것만 나간다: 하나만 넣고 하나만 나가는지
            pg.goto(base + "/documents")
            pg.locator("table a[href^='/documents/']").first.click()
            pg.wait_for_selector("#export")
            with pg.expect_navigation():
                pg.click("#export button")
            ok("문서 내보내기 표시", "제외" in pg.locator("#export button").inner_text(), pg.locator("#export").inner_text())
            pg.goto(base + "/settings")
            with pg.expect_navigation():
                pg.click("button:has-text('지금 내보내기')")

            def pushed():
                pg.goto(base + "/settings")
                return pg.locator(".badge", has_text="올림").count() > 0
            ok("내보내기 + push", wait_until(pushed, 60))
            if remote is not None:
                files = git("--git-dir", str(remote), "ls-tree", "-r", "--name-only", "main")
                ok("원격 저장소에 정제본 도착", "projects/" in files and git("--git-dir", str(remote), "rev-list", "--count", "main").strip() != "1", files[:200])
                ok("표시한 문서만 나감", files.count("documents/") == 1, files[:300])
        step("설정 저장·내보내기", _s6)

        def _s7():
            with pg.expect_navigation():
                pg.click("form[action='/settings/ai/detect'] button")
            ok("AI 도구 다시 찾기", pg.locator(".flash").count() > 0)
        step("AI 도구 다시 찾기", _s7)

        def _s8():
            pg.goto(base + "/repos")
            pg.evaluate("document.querySelectorAll('details').forEach(d => d.open = true)")
            f = pg.locator("form[action='/repos'][method=post]")
            f.locator("input[name=localPath]").fill(str(export_dir.parent / "nope-x"))
            f.locator("input[name=installHook]").uncheck()
            with pg.expect_navigation():
                f.locator("button.primary").click()
            ok("저장소 입력 검증", "폴더가 없습니다" in pg.locator(".flash").all_inner_texts()[-1])
        step("저장소 입력 검증", _s8)


        for u, code in [("/work-items/9999", 404), ("/work-items/abc", 400), ("/timeline?page=abc", 400), ("/nope", 404)]:
            r = pg.goto(base + u)
            ok(f"오류 화면 {u}", r.status == code and pg.locator("h1").count() > 0 and "Exception" not in pg.content(), r.status)

        r = pg.request.post(base + "/settings/theme", form={"theme": "light"}, headers={"Origin": "http://evil.example"}, max_redirects=0)
        ok("다른 사이트 요청 차단", r.status == 403, r.status)
        r = pg.request.get(base + "/", headers={"Host": "evil.example"})
        ok("Host 검사", r.status in (400, 403, 421), r.status)

        def _audit():
            pg.goto(base + "/settings#security")
            body = pg.locator("#security").inner_text()
            ok("보안 기록에 남음", "다른 사이트의 변경 요청 차단" in body and "다른 주소로 온 요청 차단" in body, body[:200])
        step("보안 기록에 남음", _audit)

        def _activity():
            pg.goto(base + "/usage")
            ok("활용 요약", "저장소 1개의 커밋 14건" in pg.locator("#activity").inner_text())
        step("활용 요약", _activity)

        def _bulk():
            # 모아 둔 폴더 자체가 저장소인 경우: 예전에는 그 하나만 찾았다
            work = Path(tempfile.mkdtemp(prefix="logcraft-ws-"))
            for i, d in enumerate([work] + [work / f"svc-{n:02d}" for n in range(1, 25)]):
                d.mkdir(exist_ok=True)
                git("init", "-q", cwd=d)
                git("config", "user.email", "e2e@example.com", cwd=d)
                (d / "a.txt").write_text(str(i), encoding="utf-8")
                git("add", "a.txt", cwd=d)
                git("-c", "user.name=e2e", "commit", "-q", "-m", "feat: first", cwd=d)
            pg.goto(base + "/repos")
            pg.fill("input[name=discover]", str(work))
            with pg.expect_navigation():
                pg.click("#find button:has-text('찾기')")
            ok("폴더에서 모두 찾아 미리 고르기", pg.locator("input[name=paths]:checked").count() == 25, pg.locator("#find").inner_text()[:200])
            with pg.expect_navigation():
                pg.click("button:has-text('한 번에 등록')")
            ok("저장소 한 번에 등록", "저장소 25개를 등록했습니다" in pg.locator(".flash.ok").all_inner_texts()[-1])
            pg.goto(base + "/repos?page=2")
            pg.locator(".repo summary").first.click()
            with pg.expect_navigation():
                pg.click(".repo details[open] button:has-text('비활성화')")
            ok("저장소 목록 쪽 나누기·보던 쪽 유지", pg.url.endswith("/repos?page=2") and pg.locator(".repo").count() == 6, pg.url)
            pg.check("#selected [data-check-all]")
            ok("고른 개수 표시", pg.locator("#selected [data-selected-count]").inner_text() == "6개 고름")
        step("저장소 한 번에 등록", _bulk)

        def _layout():
            # 띄어쓰기 없는 긴 이름이 칸을 밀어내면 화면이 옆으로 넘친다 (넓은 화면에서도 생겼다)
            long = "OrderSearchConditionRepositoryImplementationWithCoveringIndexAndPagination"
            pg.goto(base + "/work-items/1")
            pg.fill("input[name=title]", long)
            with pg.expect_navigation():
                pg.click("form[data-guard] button.primary")
            pg.goto(base + "/documents/1")
            pg.evaluate("document.querySelectorAll('main details').forEach(d => d.open = true)")
            pg.fill("textarea[name=contentMd]", f"## {long}\n\n`{long}.{long}`\n\n| 항목 | 값 |\n| --- | --- |\n| {long} | {long} |")
            with pg.expect_navigation():
                pg.click("form:has(textarea[name=contentMd]) button.primary")
            wide = []
            for w in (1280, 1024, 768, 390):
                pg.set_viewport_size({"width": w, "height": 900})
                for path in ["/", "/repos", "/timeline", "/work-items", "/work-items/1", "/questions", "/documents", "/documents/1", "/usage", "/settings"]:
                    pg.goto(base + path)
                    over = pg.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth")
                    if over > 0:
                        wide.append(f"{path} {w}px +{over}")
            pg.set_viewport_size({"width": 1280, "height": 720})
            ok("긴 이름에도 화면이 옆으로 넘치지 않음", not wide, wide[:4])
        step("화면 넘침", _layout)
        browser.close()

    ok("콘솔 오류 없음", not errs, errs[:2])
    ok("500 응답 없음", not bad, bad[:2])
    return results, fails


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--jar", default=str(ROOT / "target" / "logcraft.jar"))
    ap.add_argument("--port", type=int, default=18181)
    ap.add_argument("--base", help="이미 띄운 프로그램 주소 (주면 직접 띄우지 않음)")
    ap.add_argument("--export-dir", help="--base 와 함께: 내보내기용 git clone 폴더")
    ap.add_argument("--token", help="--base 와 함께: 그 프로그램 데이터 폴더의 access-token 내용")
    ap.add_argument("--launcher", help="java -jar 대신 이 실행 스크립트로 띄움 (예: 릴리스 zip 을 푼 폴더의 run.sh)")
    ap.add_argument("--keep", action="store_true", help="임시 폴더를 지우지 않음 (실패 원인 확인용)")
    a = ap.parse_args()

    tmp = Path(tempfile.mkdtemp(prefix="logcraft-e2e-"))
    proc = None
    try:
        if a.base:
            base, remote = a.base.rstrip("/"), None
            export_dir = Path(a.export_dir) if a.export_dir else prepare_export_repo(tmp)[1]
        elif a.launcher:
            remote, export_dir = prepare_export_repo(tmp)
            proc, base = start_app(Path(), tmp, a.port, Path(a.launcher).resolve())
        else:
            jar = Path(a.jar)
            if not jar.exists():
                raise SystemExit(f"{jar} 가 없습니다. 먼저 ./mvnw -B -ntp package -DskipTests")
            remote, export_dir = prepare_export_repo(tmp)
            proc, base = start_app(jar, tmp, a.port)

        token = a.token if a.base else (tmp / "demo-home" / "access-token").read_text(encoding="utf-8").strip()
        if not token:
            raise SystemExit("--base 로 붙을 때는 --token 이 필요합니다")
        results, fails = run_checks(base, export_dir, remote, token)

        log = tmp / "app.log"
        if log.exists():
            errors = [l for l in log.read_text(encoding="utf-8", errors="replace").splitlines() if " ERROR " in l]
            results.append(("OK   " if not errors else "FAIL ") + "로그에 ERROR 없음" + ("" if not errors else " — " + errors[0][:200]))
            fails += 1 if errors else 0
        print("\n".join(results))
        print(f"\n실패 {fails}건 / {len(results)}항목")
        return 1 if fails else 0
    finally:
        if proc is not None:
            proc.send_signal(signal.SIGTERM) if os.name != "nt" else proc.terminate()
            try:
                proc.wait(30)
            except subprocess.TimeoutExpired:
                proc.kill()
        # 실패 원인을 볼 수 있게 프로그램 로그는 target/ 에 남긴다 (CI 에서 올림)
        if (tmp / "app.log").exists() and (ROOT / "target").is_dir():
            shutil.copy(tmp / "app.log", ROOT / "target" / "e2e-app.log")
        if a.keep or os.environ.get("E2E_KEEP"):
            print(f"임시 폴더: {tmp}")
        else:
            shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
