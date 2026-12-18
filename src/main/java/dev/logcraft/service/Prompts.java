package dev.logcraft.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 프롬프트는 코드가 아니라 src/main/resources/prompts/*.md 파일에 있다.
 * <p>
 * 파일 첫 줄의 {@code <!-- version: N -->} 이 그 프롬프트의 버전이고, 결과(커밋·작업·문서)에 함께 기록된다.
 * 프롬프트마다 버전이 따로라서, 예를 들어 문서 프롬프트만 고치면 이미 분석한 커밋은 다시 분석하지 않아도 된다.
 * <p>
 * 내용을 고치고 버전을 올리지 않으면 PromptFingerprintTest 가 빌드를 실패시킨다.
 * 자세한 절차: docs/PROMPTS.md
 */
public final class Prompts {

    /** 이름, 버전, 실제로 LLM에 보내는 글 */
    public record Prompt(String name, int version, String text) {
        /** DB에 기록하는 버전 표기 (예: v1) */
        public String label() {
            return "v" + version;
        }
    }

    private static final Pattern HEADER = Pattern.compile("\\A<!-- version: (\\d+) -->\\n");
    private static final Pattern INCLUDE = Pattern.compile("\\{\\{include:([a-z0-9_-]+)}}");
    static final List<String> DOC_TYPES = List.of("REPORT", "EVAL", "RESUME", "CAREER", "PORTFOLIO");
    /** 문서 프롬프트에 들어가는 조각 파일 (버전 검사에 포함) */
    private static final List<String> DOC_PARTS = List.of("document-custom", "document-audience-external", "document-audience-internal");

    public static final Prompt COMMIT_ANALYSIS = load("commit-analysis");
    public static final Prompt WORK_GROUPING = load("work-grouping");
    public static final Prompt WORK_SUMMARY = load("work-summary");
    /** 문서 프롬프트의 뼈대 ({{spec}} 자리에 문서 종류별 지시, {{focus}} 자리에 강조할 관점) */
    public static final Prompt DOCUMENT = load("document");
    public static final Prompt ASSISTANT = load("assistant");
    public static final Prompt SANITIZE = load("sanitize");
    public static final Prompt SUGGEST_DOC_TEMPLATE = load("suggest-doc-template");
    public static final Prompt SUGGEST_MASKS = load("suggest-masks");
    public static final Prompt TRANSLATE_DOCUMENT = load("translate-document");

    public static final List<Prompt> ALL = List.of(COMMIT_ANALYSIS, WORK_GROUPING, WORK_SUMMARY, DOCUMENT, ASSISTANT, SANITIZE,
            SUGGEST_DOC_TEMPLATE, SUGGEST_MASKS, TRANSLATE_DOCUMENT);

    private Prompts() {}

    public static String document(String type, String focus, String language) {
        String spec = DOC_TYPES.contains(type) ? raw("document-" + type.toLowerCase()) : "문서 종류: " + type + "\n";
        return fill(spec, focus, language);
    }

    /** 사용자가 정의한 문서 종류의 프롬프트 */
    public static String customDocument(String name, String instruction, boolean external, String focus, String language) {
        String spec = raw("document-custom")
                .replace("{{name}}", name.trim())
                .replace("{{audience}}", raw(external ? "document-audience-external" : "document-audience-internal").strip())
                .replace("{{instruction}}", instruction.strip());
        return fill(spec, focus, language);
    }

    private static String fill(String spec, String focus, String language) {
        return DOCUMENT.text().replace("{{spec}}", spec.endsWith("\n") ? spec : spec + "\n")
                .replace("{{focus}}", focus == null || focus.isBlank() ? "지정 없음" : focus.trim())
                .replace("{{language}}", language == null || language.isBlank() ? "한국어" : language);
    }

    /** 버전 검사용: 이 프롬프트를 바꾸는 모든 글 (문서는 종류별 지시까지 포함) */
    static String fingerprintSource(Prompt p) {
        if (p != DOCUMENT) return p.text();
        StringBuilder sb = new StringBuilder(p.text());
        for (String t : DOC_TYPES) sb.append("\n--- ").append(t).append('\n').append(raw("document-" + t.toLowerCase()));
        for (String part : DOC_PARTS) sb.append("\n--- ").append(part).append('\n').append(raw(part));
        return sb.toString();
    }

    private static Prompt load(String name) {
        String file = raw(name);
        Matcher m = HEADER.matcher(file);
        if (!m.find()) throw new IllegalStateException("prompts/" + name + ".md 첫 줄에 <!-- version: N --> 이 없습니다");
        return new Prompt(name, Integer.parseInt(m.group(1)), resolve(file.substring(m.end())));
    }

    /** {{include:이름}} 을 그 파일 내용(버전 줄 제외)으로 바꾼다 */
    private static String resolve(String text) {
        Matcher m = INCLUDE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String inc = HEADER.matcher(raw(m.group(1))).replaceFirst("");
            m.appendReplacement(sb, Matcher.quoteReplacement(inc));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String raw(String name) {
        try (InputStream in = Prompts.class.getResourceAsStream("/prompts/" + name + ".md")) {
            if (in == null) throw new IllegalStateException("prompts/" + name + ".md 가 없습니다");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
