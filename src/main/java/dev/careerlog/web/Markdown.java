package dev.careerlog.web;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.springframework.stereotype.Component;

import java.util.List;

/** 화면에서 Markdown을 HTML로 보여 준다. 원문 HTML은 이스케이프한다. */
@Component("md")
public class Markdown {

    private final List<Extension> ext = List.of(TablesExtension.create());
    private final Parser parser = Parser.builder().extensions(ext).build();
    private final HtmlRenderer renderer = HtmlRenderer.builder().extensions(ext).escapeHtml(true).sanitizeUrls(true).build();

    public String html(String markdown) {
        if (markdown == null) return "";
        return renderer.render(parser.parse(markdown));
    }
}
