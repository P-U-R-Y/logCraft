package dev.careerlog.git;

import dev.careerlog.config.AppProperties;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/** lock 파일, 빌드 산출물, 이미지처럼 분석할 가치가 없는 파일을 거른다. */
@Component
public class ExcludeMatcher {

    private final List<Pattern> patterns;

    public ExcludeMatcher(AppProperties app) {
        this.patterns = app.diff().excludePatterns().stream().map(ExcludeMatcher::globToRegex).toList();
    }

    public boolean excluded(String path) {
        String p = "/" + path.replace('\\', '/');
        for (Pattern pt : patterns) {
            if (pt.matcher(p).matches()) return true;
        }
        return false;
    }

    static Pattern globToRegex(String glob) {
        String g = glob.startsWith("/") || glob.startsWith("**") ? glob : "/" + glob;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < g.length(); i++) {
            char c = g.charAt(i);
            if (c == '*') {
                if (i + 1 < g.length() && g.charAt(i + 1) == '*') {
                    sb.append(".*");
                    i++;
                } else {
                    sb.append("[^/]*");
                }
            } else if (c == '?') {
                sb.append("[^/]");
            } else if ("\\.[]{}()+-^$|".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE);
    }
}
