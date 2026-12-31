package dev.logcraft.web;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * LLM 이 쓴 문서와 AI 비서 답변은 Markdown → HTML 로 그려 th:utext 로 넣는다.
 * 라이브러리를 올려도 원문 HTML·스크립트 링크가 그대로 나가지 않는지 확인한다.
 */
class MarkdownSafetyTest {

    private final Markdown md = new Markdown();

    @Test
    void rawHtmlIsEscaped() {
        String html = md.html("안녕 <script>alert(1)</script> <img src=x onerror=alert(1)>");
        assertFalse(html.contains("<script"), html);
        assertFalse(html.contains("<img"), html);
        assertTrue(html.contains("&lt;script&gt;"), html);
    }

    @Test
    void dangerousLinksAreNeutralised() {
        String html = md.html("[눌러](javascript:alert(1)) ![x](data:text/html;base64,PHNjcmlwdD4=)");
        assertFalse(html.toLowerCase().contains("javascript:"), html);
        assertFalse(html.toLowerCase().contains("data:text/html"), html);
        String tricky = md.html("[a](java\tscript:alert(1)) [b](VBSCRIPT:x) ![c](javascript:x)");
        // 링크가 되지 못한 글자는 그냥 글로 남아도 된다. 속성(href·src) 안에 스크립트 주소가 없으면 안전하다
        assertFalse(tricky.toLowerCase().matches("(?s).*(href|src)=\"[^\"]*script[^\"]*\".*"), tricky);
    }

    @Test
    void safeImagesAndRelativeLinksAreKept() {
        String html = md.html("![p](data:image/png;base64,iVBORw0KGgo=) [작업](/work-items/3) [메일](mailto:a@b.c)");
        assertTrue(html.contains("src=\"data:image/png;base64,iVBORw0KGgo=\""), html);
        assertTrue(html.contains("href=\"/work-items/3\""), html);
        assertTrue(html.contains("href=\"mailto:a@b.c\""), html);
    }

    /** 제출할 때 빼야 하는 근거 번호만 표시하고, 비슷하게 생긴 다른 괄호는 두어야 한다 */
    @Test
    void sourceNumbersAreMarkedInAnyLanguage() {
        String html = md.document("- 연동 (근거: W12, W15)\n- API (Source: W3)\n- 連携 (根拠：W7、W8)\n\n| 항목 | 현황 |\n|---|---|\n| 이관 | 진행 중 (근거: W9) |", id -> null);
        assertEquals(4, html.split("<span class=\"ref\">", -1).length - 1, html);
        assertTrue(html.contains("연동<span class=\"ref\"> (근거: W12, W15)</span>"), html);
        String other = md.document("WAS (포트: 8080), 심각도 (CVE-2026-1: 높음), (W12), W12 배포, <b>(근거: W1)</b>", id -> null);
        assertEquals(1, other.split("class=\"ref\"", -1).length - 1, other);
        assertTrue(other.contains("&lt;b&gt;"), other);
        assertEquals("", md.document(null, id -> null));
        // 있는 작업만 링크하고, 작업 내용은 글로만 넣는다
        String linked = md.document("연동 (근거: W1, W2)", id -> id == 1 ? "제목 \"><script>x</script>" : null);
        assertTrue(linked.contains("<a href=\"/work-items/1\" title=\"제목 &quot;&gt;&lt;script&gt;x&lt;/script&gt;\">W1</a>, W2)"), linked);
    }

    @Test
    void normalMarkdownStillRenders() {
        String html = md.html("# 제목\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n[링크](https://example.com)");
        assertTrue(html.contains("<h1>제목</h1>"), html);
        assertTrue(html.contains("<table>"), html);
        assertTrue(html.contains("href=\"https://example.com\""), html);
    }
}
