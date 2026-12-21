package dev.logcraft.service;

import java.util.regex.Matcher;
import dev.logcraft.llm.SecretRedactor;
import dev.logcraft.domain.MaskRule;
import dev.logcraft.domain.Repo;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 규칙 기반 정제: 고객사·프로젝트 이름 치환, 사용자 규칙, 이메일·URL·IP·식별자·경로 제거 */
@Component
public class Sanitizer {

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern URL = Pattern.compile("https?://\\S+");
    /** 주소 없이 적힌 도메인 (예: api.example.co.kr, intra.company.com) */
    private static final Pattern DOMAIN = Pattern.compile(
            "\\b(?:[a-z0-9-]+\\.)+(?:com|net|org|io|kr|jp|local|internal|corp)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern IPV4 = Pattern.compile("\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?\\b");
    /** snake_case 식별자 (테이블·컬럼 이름일 가능성이 큼) */
    private static final Pattern SNAKE = Pattern.compile("\\b[A-Za-z][A-Za-z0-9]*_[A-Za-z0-9_]+\\b");
    /** 파일 경로 (a/b/c 형태 3단 이상) */
    private static final Pattern PATH = Pattern.compile("\\b[\\w.-]+(/[\\w.-]+){2,}\\b");
    /** 패키지·클래스 경로 (com.company.xxx) */
    private static final Pattern PACKAGE = Pattern.compile("\\b(com|kr|net|org|io)\\.[a-z0-9_]+(\\.[A-Za-z0-9_]+)+\\b");

    private final RepoMapper repos;
    private final SettingsMapper settings;

    public Sanitizer(RepoMapper repos, SettingsMapper settings) {
        this.repos = repos;
        this.settings = settings;
    }

    public String sanitize(String text) {
        if (text == null) return null;
        String t = SecretRedactor.redact(text);
        // 주소류를 먼저 지운다 (이름을 먼저 바꾸면 'dev@고객사.com' 처럼 패턴이 깨져 남는다)
        t = EMAIL.matcher(t).replaceAll("(이메일)");
        t = URL.matcher(t).replaceAll("(URL)");
        t = IPV4.matcher(t).replaceAll("(서버 주소)");
        t = DOMAIN.matcher(t).replaceAll("(도메인)");
        for (Repo r : repos.findAll()) {
            // 대소문자가 달라도 바꾼다 (예: ACME, Acme, acme)
            if (notBlank(r.clientName)) t = replaceIgnoreCase(t, r.clientName.trim(), "고객사");
            if (notBlank(r.projectName) && !r.projectName.equals(r.exportName)) {
                t = replaceIgnoreCase(t, r.projectName.trim(), r.exportName);
            }
        }
        List<MaskRule> rules = settings.maskRules();
        for (MaskRule m : rules) {
            if (m.isRegex) {
                try {
                    t = t.replaceAll(m.pattern, m.replacement == null ? "" : m.replacement);
                } catch (RuntimeException e) {
                    // 규칙 하나를 건너뛰고 계속하면 지우려던 말이 그대로 밖으로 나간다: 내보내기를 멈춘다
                    throw new MaskRuleException(m.id, "정제 규칙을 적용하지 못해 내보내기를 멈췄습니다: '" + m.pattern + "' → '"
                            + m.replacement + "' (" + reason(e) + "). 설정 → 내보내기 정제 규칙에서 고치거나 지우세요");
                }
            } else {
                t = t.replace(m.pattern, m.replacement == null ? "" : m.replacement);
            }
        }
        t = PACKAGE.matcher(t).replaceAll("(내부 패키지)");
        t = PATH.matcher(t).replaceAll("(파일 경로)");
        t = SNAKE.matcher(t).replaceAll("(내부 식별자)");
        return t;
    }

    /**
     * 규칙이 실제로 동작하는지. 문제가 없으면 null, 있으면 이유.
     * 정규식은 찾을 말뿐 아니라 바꿀 말도 본다: 바꿀 말의 $ 와 \ 는 특수 문자라
     * ($ 뒤에 없는 그룹 번호, 끝에 혼자 남은 \ 등) 찾을 말이 맞아도 바꾸는 순간 실패한다.
     */
    public static String problem(String pattern, String replacement, boolean isRegex) {
        if (pattern == null || pattern.isBlank()) return "찾을 말이 비어 있습니다";
        if (!isRegex) return null;
        Pattern p;
        try {
            p = Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            return "정규식이 올바르지 않습니다: " + e.getDescription();
        }
        try {
            // 빈 문자열에도 반드시 한 번 맞는 패턴을 만들어 바꿀 말을 실제로 적용해 본다 (그룹 번호는 그대로)
            Pattern probe = Pattern.compile("(?:" + p.pattern() + ")|", p.flags());
            probe.matcher("").replaceAll(replacement == null ? "" : replacement);
        } catch (PatternSyntaxException e) {
            return null; // 감싸기만 안 되는 특이한 정규식(주석 모드 등): 실제 적용 때 다시 확인된다
        } catch (RuntimeException e) {
            return "바꿀 말을 적용할 수 없습니다 (" + reason(e) + "). $ 나 \\ 를 글자 그대로 쓰려면 앞에 \\ 를 붙이세요";
        }
        return null;
    }

    private static String reason(RuntimeException e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m.lines().findFirst().orElse(m);
    }

    /** 정제 규칙 적용 실패. 메시지에는 규칙 내용이 있어 화면에만 보여 주고, 보안 기록에는 규칙 번호만 남긴다 */
    public static class MaskRuleException extends IllegalStateException {
        public final Long ruleId;

        MaskRuleException(Long ruleId, String message) {
            super(message);
            this.ruleId = ruleId;
        }
    }

    static String replaceIgnoreCase(String text, String word, String replacement) {
        return Pattern.compile(Pattern.quote(word), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
