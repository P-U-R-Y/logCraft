package dev.logcraft.web;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.html.UrlSanitizer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.util.List;
import java.util.Locale;
import java.util.function.LongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 화면에서 Markdown을 HTML로 보여 준다. LLM 이 쓴 글도 여기로 오므로:
 * 원문 HTML 은 이스케이프하고, 링크·그림 주소는 허용한 형식만 남긴다.
 */
@Component("md")
public class Markdown {

    private final List<Extension> ext = List.of(TablesExtension.create());
    private final Parser parser = Parser.builder().extensions(ext).build();
    private final HtmlRenderer renderer = HtmlRenderer.builder().extensions(ext)
            .escapeHtml(true).sanitizeUrls(true).urlSanitizer(new StrictUrls()).build();

    public String html(String markdown) {
        if (markdown == null) return "";
        return renderer.render(parser.parse(markdown));
    }

    /** (근거: W12, W15), (Source: W12) — 어느 언어든 괄호 안이 '짧은 말: W번호들' 인 것 */
    private static final Pattern REF = Pattern.compile("\\s*\\([^()<>:：]{1,12}[:：]\\s*W\\d+(?:\\s*[,、]\\s*W\\d+)*\\)");

    private static final Pattern WORK = Pattern.compile("W(\\d{1,9})");

    /**
     * 문서 본문: 근거 번호를 따로 표시해, 인쇄하거나 제출용으로 복사할 때 뺄 수 있게 한다.
     * 번호를 누르면 그 작업으로 가고, 올려 두면 내용이 보인다 (문장이 사실인지 그 자리에서 확인하게).
     * @param hint 작업 번호 → 보여 줄 내용. 지워진 작업이면 null (링크하지 않는다)
     */
    public String document(String markdown, LongFunction<String> hint) {
        return REF.matcher(html(markdown)).replaceAll(m -> Matcher.quoteReplacement("<span class=\"ref\">" + WORK.matcher(m.group()).replaceAll(w -> {
            String h = hint.apply(Long.parseLong(w.group(1)));
            return Matcher.quoteReplacement(h == null ? w.group() : "<a href=\"/work-items/" + w.group(1) + "\" title=\"" + HtmlUtils.htmlEscape(h) + "\">" + w.group() + "</a>");
        }) + "</span>"));
    }

    /**
     * 링크는 http·https·mailto·이 화면 안의 주소만, 그림은 http·https·이 화면 안의 주소와 data:image/(png|jpeg|gif|webp)만.
     * 라이브러리 기본 규칙은 그림에 data: 를 모두 허용해(data:text/html 등) 더 좁힌다.
     */
    static final class StrictUrls implements UrlSanitizer {
        private static final Pattern SCHEME = Pattern.compile("^([a-z][a-z0-9+.-]*):");
        private static final Pattern SAFE_DATA_IMAGE = Pattern.compile("^data:image/(png|jpeg|gif|webp);base64,[a-z0-9+/=]+$");

        @Override
        public String sanitizeLinkUrl(String url) {
            return allowed(url, List.of("http", "https", "mailto")) ? url : "";
        }

        @Override
        public String sanitizeImageUrl(String url) {
            String u = clean(url);
            if (SAFE_DATA_IMAGE.matcher(u).matches()) return url;
            return allowed(url, List.of("http", "https")) ? url : "";
        }

        private static boolean allowed(String url, List<String> schemes) {
            String u = clean(url);
            var m = SCHEME.matcher(u);
            return !m.find() || schemes.contains(m.group(1)); // 스킴이 없으면 이 화면 안의 주소
        }

        /** 브라우저가 무시하는 공백·제어 문자를 빼고 비교 (예: "java\tscript:") */
        private static String clean(String url) {
            return url == null ? "" : url.replaceAll("[\\x00-\\x20]", "").toLowerCase(Locale.ROOT);
        }
    }
}
