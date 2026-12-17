package dev.careerlog.service;

import dev.careerlog.domain.MaskRule;
import dev.careerlog.domain.Repo;
import dev.careerlog.mapper.RepoMapper;
import dev.careerlog.mapper.SettingsMapper;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/** 규칙 기반 정제: 고객사·프로젝트 이름 치환, 사용자 규칙, 이메일·URL·IP·식별자·경로 제거 */
@Component
public class Sanitizer {

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern URL = Pattern.compile("https?://\\S+");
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
        String t = text;
        for (Repo r : repos.findAll()) {
            if (notBlank(r.clientName)) t = t.replace(r.clientName, "고객사");
            if (notBlank(r.projectName) && !r.projectName.equals(r.exportName)) t = t.replace(r.projectName, r.exportName);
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
        t = EMAIL.matcher(t).replaceAll("(이메일)");
        t = URL.matcher(t).replaceAll("(URL)");
        t = IPV4.matcher(t).replaceAll("(서버 주소)");
        t = PACKAGE.matcher(t).replaceAll("(내부 패키지)");
        t = PATH.matcher(t).replaceAll("(파일 경로)");
        t = SNAKE.matcher(t).replaceAll("(내부 식별자)");
        return t;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
