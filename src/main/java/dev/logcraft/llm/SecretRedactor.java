package dev.logcraft.llm;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LLM 에 보내거나 밖으로 내보내기 전에 비밀값을 가린다.
 * 커밋 diff 에는 실수로 넣은 키·비밀번호·토큰이 섞여 있을 수 있고, 그대로 보내면 외부 서비스에 남는다.
 * 완벽한 탐지는 불가능하므로 '흔한 형태'를 넓게 잡고, 민감한 파일은 아예 diff 에서 빼는 것(제외 패턴)과 함께 쓴다.
 */
public final class SecretRedactor {

    public static final String MASK = "[비밀값 가림]";

    /** 값 전체가 비밀인 형태 */
    private static final List<Pattern> TOKENS = List.of(
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?(-----END [A-Z ]*PRIVATE KEY-----|\\z)"),
            Pattern.compile("\\bAKIA[0-9A-Z]{16}\\b"),                                  // AWS access key
            Pattern.compile("\\b(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{30,}\\b"),            // GitHub token
            Pattern.compile("\\bgithub_pat_[A-Za-z0-9_]{30,}\\b"),
            Pattern.compile("\\bsk-ant-[A-Za-z0-9_-]{20,}\\b"),                         // Anthropic
            Pattern.compile("\\bsk-(proj-)?[A-Za-z0-9_-]{20,}\\b"),                     // OpenAI 등
            Pattern.compile("\\bxox[abposr]-[A-Za-z0-9-]{10,}\\b"),                     // Slack
            Pattern.compile("\\bAIza[0-9A-Za-z_-]{35}\\b"),                             // Google API key
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b") // JWT
    );

    /** 주소 안의 계정 정보: scheme://user:password@host */
    private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)([^/\\s:@]+):([^/\\s@]+)@");

    /** key = value 형태에서 이름이 비밀처럼 보이면 값만 가린다 (password=..., "apiKey": "...", SECRET: ...) */
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?i)([\"']?[A-Za-z0-9_.-]*(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|private[_-]?key|client[_-]?secret|credential)[A-Za-z0-9_.-]*[\"']?\\s*[:=]\\s*)"
                    + "(\"[^\"\\n]{4,}\"|'[^'\\n]{4,}'|[^\\s,;\"'}{()\\n]{6,})");

    private SecretRedactor() {}

    /** 가린 자리 수 (redact 결과에서 세면 이번에 가린 개수를 알 수 있다) */
    public static int count(String text) {
        if (text == null || text.isEmpty()) return 0;
        int n = 0;
        for (int i = text.indexOf(MASK); i >= 0; i = text.indexOf(MASK, i + MASK.length())) n++;
        return n;
    }

    public static String redact(String text) {
        if (text == null || text.isEmpty()) return text;
        String t = text;
        for (Pattern p : TOKENS) t = p.matcher(t).replaceAll(Matcher.quoteReplacement(MASK));
        t = URL_CREDENTIALS.matcher(t).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "@");
        Matcher m = ASSIGNMENT.matcher(t);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String value = m.group(3);
            // 설정 참조(${...}), 빈 값, 이미 가린 값은 그대로 둔다
            boolean quoted = value.startsWith("\"") || value.startsWith("'");
            boolean placeholder = value.contains("${") || value.contains(MASK)
                    || value.matches("[\"']?(null|true|false|none|changeme)[\"']?")
                    // 따옴표 없는 값이 식별자·호출처럼 보이면 코드다 (예: tokenExpired = isExpired(t))
                    || (!quoted && value.matches("[A-Za-z_][A-Za-z0-9_.]*") && !value.matches(".*\\d.*"));
            m.appendReplacement(sb, Matcher.quoteReplacement(placeholder ? m.group() : m.group(1) + MASK));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
