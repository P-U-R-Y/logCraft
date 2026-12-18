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

    @Test
    void normalMarkdownStillRenders() {
        String html = md.html("# 제목\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n[링크](https://example.com)");
        assertTrue(html.contains("<h1>제목</h1>"), html);
        assertTrue(html.contains("<table>"), html);
        assertTrue(html.contains("href=\"https://example.com\""), html);
    }
}
