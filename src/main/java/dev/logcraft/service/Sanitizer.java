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
                    t = t.replaceAll(m.pattern, m.replacement);
                } catch (Exception ignore) {
                    // 잘못된 정규식은 건너뜀
                }
            } else {
                t = t.replace(m.pattern, m.replacement);
            }
        }
        t = PACKAGE.matcher(t).replaceAll("(내부 패키지)");
        t = PATH.matcher(t).replaceAll("(파일 경로)");
        t = SNAKE.matcher(t).replaceAll("(내부 식별자)");
        return t;
    }

    static String replaceIgnoreCase(String text, String word, String replacement) {
        return Pattern.compile(Pattern.quote(word), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                .matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
