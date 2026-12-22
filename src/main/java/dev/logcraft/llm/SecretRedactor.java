package dev.logcraft.llm;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LLM 에 보내거나 밖으로 내보내기 전에 비밀값을 가린다. LLM 으로 나가는 글은 모두 {@link LlmRouter} 에서 여기를 거친다.
 * 커밋 diff 에는 실수로 넣은 키·비밀번호·토큰이 섞여 있을 수 있고, 그대로 보내면 외부 서비스에 남는다.
 * 완벽한 탐지는 불가능하므로 '흔한 형태'를 넓게 잡고, 민감한 파일은 아예 diff 에서 빼는 것(제외 패턴)과 함께 쓴다.
 *
 * <p>코드까지 가리면 분석이 흐려지므로 파일 종류로 구별한다: 설정 파일의 {@code password=qwerty} 는 비밀번호지만
 * 코드의 {@code password = userPassword} 는 변수다. diff 의 파일 이름을 보고 설정 파일 안에서만 넓게 가린다.</p>
 */
public final class SecretRedactor {

    public static final String MASK = "[비밀값 가림]";

    /** 값 전체가 비밀인 형태 */
    private static final List<Pattern> TOKENS = List.of(
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?(-----END [A-Z ]*PRIVATE KEY-----|\\z)"),
            Pattern.compile("\\b(AKIA|ASIA)[0-9A-Z]{16}\\b"),                           // AWS access key
            Pattern.compile("\\b(ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{30,}\\b"),            // GitHub token
            Pattern.compile("\\bgithub_pat_[A-Za-z0-9_]{30,}\\b"),
            Pattern.compile("\\bglpat-[A-Za-z0-9_-]{20,}"),                             // GitLab
            Pattern.compile("\\bnpm_[A-Za-z0-9]{36,}\\b"),
            Pattern.compile("\\bhf_[A-Za-z0-9]{30,}\\b"),                               // Hugging Face
            Pattern.compile("\\b[sr]k_(live|test)_[A-Za-z0-9]{16,}\\b"),                // Stripe 등 결제
            Pattern.compile("\\bsk-ant-[A-Za-z0-9_-]{20,}\\b"),                         // Anthropic
            Pattern.compile("\\bsk-(proj-)?[A-Za-z0-9_-]{20,}\\b"),                     // OpenAI 등
            Pattern.compile("\\bxox[abposr]-[A-Za-z0-9-]{10,}\\b"),                     // Slack
            Pattern.compile("https://hooks\\.slack\\.com/services/[A-Za-z0-9/_-]+"),
            Pattern.compile("\\bAIza[0-9A-Za-z_-]{35}\\b"),                             // Google API key
            Pattern.compile("\\bGOCSPX-[A-Za-z0-9_-]{20,}"),                            // Google OAuth client secret
            Pattern.compile("\\b\\d{8,10}:AA[A-Za-z0-9_-]{33}\\b"),                     // Telegram bot
            Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b"), // JWT
            // 개인정보: 주민등록번호(생년월일이 맞는 것만), 휴대폰
            Pattern.compile("(?<![\\d-])\\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])-[1-8]\\d{6}(?![\\d-])"),
            Pattern.compile("(?<![\\d-])01[016789]-\\d{3,4}-\\d{4}(?![\\d-])")
    );

    /** 카드번호. 주문번호와 구별하려고 카드번호 검증식(Luhn)이 맞는 것만 */
    private static final Pattern CARD = Pattern.compile("(?<![\\d-])\\d{4}-\\d{4}-\\d{4}-\\d{4}(?![\\d-])");

    /** 주소 안의 계정 정보: scheme://user:password@host */
    private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]{0,30}://)([^/\\s:@]+):([^/\\s@]+)@");

    /** 비밀처럼 보이는 이름에 들어 있는 말 */
    private static final String WORD = "(?:password|passwd|pwd|passphrase|secret|token|credential"
            + "|(?:api|access|private|secret|account|signing|encryption|encrypt|master)[_-]?key)";
    /** 앞은 80자까지, 뒤는 되돌아가지 않게(*+): 공백 없는 긴 글에서 느려지지 않게 */
    private static final String NAME = "[A-Za-z0-9_.-]{0,80}" + WORD + "[A-Za-z0-9_.-]*+";
    /** 이름의 처음부터만 맞춘다 (긴 글자열에서 자리마다 다시 찾느라 느려지지 않게) */
    private static final String START = "(?<![A-Za-z0-9_.-])";

    /** key = value 형태에서 이름이 비밀처럼 보이면 값만 가린다 (password=..., "apiKey": "...", SECRET: ...) */
    private static final Pattern ASSIGNMENT = Pattern.compile("(?i)" + START + "([\"']?(" + NAME + ")[\"']?(\\s*[:=]\\s*))"
            + "(\"[^\"\\n]{4,}\"|'[^'\\n]{4,}'|[^\\s,;\"'}{()\\n]{4,})");

    /** 설정 파일의 한 줄: 값이 줄 끝까지다 (특수 문자가 든 비밀번호를 중간에서 자르지 않게) */
    private static final Pattern CONFIG_LINE = Pattern.compile("(?i)^([+\\- ]?\\s*(?:-\\s+|export\\s+)?[\"']?(" + NAME
            + ")[\"']?\\s*[:=]\\s*)(\\S.*?)(\\s*)$");

    /** &lt;password&gt;...&lt;/password&gt; */
    private static final Pattern XML_TAG = Pattern.compile("(?i)(<(" + NAME + ")>\\s*)([^<>\\n]{4,}?)(\\s*</)");
    /** &lt;property name="password" value="..."/&gt; */
    private static final Pattern XML_ATTRIBUTE = Pattern.compile("(?i)(\\b(?:name|key|id)\\s*=\\s*[\"'](" + NAME
            + ")[\"']\\s+value\\s*=\\s*[\"'])([^\"'\\n]{4,})([\"'])");
    /** IDENTIFIED BY '...', PASSWORD '...' */
    private static final Pattern SQL = Pattern.compile("(?i)(\\b(?:identified\\s+(?:with\\s+\\S+\\s+)?by|password)\\s+)('[^'\\n]{4,}'|\"[^\"\\n]{4,}\")");
    /** Authorization: Bearer ..., Basic ... */
    private static final Pattern AUTH_SCHEME = Pattern.compile("(?i)(\\b(?:bearer|basic)\\s+)([A-Za-z0-9._~+/-]{12,}={0,2})");
    /** setPassword("..."), .secretKey("...") */
    private static final Pattern CALL = Pattern.compile("(?i)" + "(?<![A-Za-z0-9_])" + "(([A-Za-z0-9_]{0,60}" + WORD + "s?)\\s*\\(\\s*)(\"[^\"\\n]{4,}\"|'[^'\\n]{4,}')(?=\\s*\\))");
    /** put("password", "..."), setProperty("db.password", "...") */
    private static final Pattern PAIR = Pattern.compile("(?i)([\"'](" + NAME + ")[\"']\\s*,\\s*)(\"[^\"\\n]{4,}\"|'[^'\\n]{4,}')");
    /** 비밀번호: ... (커밋 메시지·메모) */
    private static final Pattern KOREAN = Pattern.compile("((?:비밀번호|패스워드|비번)\\s*[:=]\\s*)([\\x21-\\x7E]{4,})");

    private static final Pattern DIFF_FILE = Pattern.compile("^diff --git .* b/(.*?)\"?$");
    private static final Pattern CONFIG_FILE = Pattern.compile("(?i).*\\.(properties|ya?ml|env|ini|conf|cfg|cnf|toml)$|(?:.*/)?\\.env[^/]*$|(?:.*/)?\\.(npmrc|netrc|pgpass)$");

    /** 이름이 비밀값 자체가 아니라 그 속성을 뜻한다: token-type, password-encoder, secret-name … */
    private static final Pattern ATTRIBUTE_NAME = Pattern.compile("(?i)existing.*|.*[._-]existing.*|.*(type|name|expir\\w*|ttl|validity|seconds|millis|minutes|hours|days|ms|timeout|duration|interval"
            + "|length|size|count|limit|max|min|enabled|required|encoder|policy|algorithm|provider|store|issuer|header|prefix|path|file|dir|url|uri|endpoint|field|param\\w*|column|strategy|usage|id)s?$");
    private static final Pattern LIFETIME = Pattern.compile("(?i).*(seconds|minutes|hours|days|validity|expir).*");
    private static final Pattern LIFETIME_VALUE = Pattern.compile("[\"']?\\d+\\s*[a-zA-Z]{0,7}[\"']?");
    /** 설정 파일의 줄 끝 주석 */
    private static final Pattern COMMENT = Pattern.compile("\\s+#.*$");
    /** max-tokens, input_tokens 같은 LLM 사용량 */
    private static final Pattern TOKEN_COUNT = Pattern.compile("(?i).*tokens$");
    /** 속성 값으로 흔한 모양: 낱말·경로·숫자·기간. 숫자와 글자가 섞인 값은 속성 이름이어도 가린다 */
    private static final Pattern ATTRIBUTE_VALUE = Pattern.compile("[\"']?(?:[A-Za-z_./:-]+|\\d+\\s*(?:ms|s|m|h|d|days?|seconds?|minutes?|hours?)?)[\"']?");
    /** 비밀값 자리에 오는 자료형·빈 값·예시 */
    private static final Pattern NOT_A_VALUE = Pattern.compile("(?i)[\"']?(?:null|nil|none|undefined|true|false|yes|no|string|str|text|number|int|integer|long|boolean|bool|any|object"
            + "|varchar.*|bytes|optional|required|changeme|password|passwd|secret|token|[*x.]+|<.*>|\\|[-+]?|>[-+]?|&.*|!.*|read|write|inherit|#\\s.*|[\\[\\]{}\\s]+)[\"']?");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z_$.:]*");
    private static final Pattern PASSWORD_NAME = Pattern.compile("(?i).*(password|passwd|pwd|passphrase|secret)$");
    /** 비밀값을 넣는 것이 아니라 꺼내거나 검사하는 이름: getToken("Authorization"), hasSecret("db") */
    private static final Pattern READER = Pattern.compile("(?i)^(get|has|is|find|check|parse|validate|verify|extract|resolve|remove|delete|clear|load|read|fetch|lookup|require|mask|hide|redact)\\w*");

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
        t = replace(CARD, t, m -> luhn(m.group()) ? MASK : null);
        t = byFile(t);
        t = replace(XML_TAG, t, m -> keep(m.group(2), m.group(3)) ? null : m.group(1) + MASK + m.group(4));
        t = replace(XML_ATTRIBUTE, t, m -> keep(m.group(2), m.group(3)) ? null : m.group(1) + MASK + m.group(4));
        t = replace(SQL, t, m -> reference(m.group(2)) ? null : m.group(1) + MASK);
        t = replace(AUTH_SCHEME, t, m -> randomLooking(m.group(2)) ? m.group(1) + MASK : null);
        t = replace(CALL, t, m -> READER.matcher(m.group(2)).matches() || keep(m.group(2), m.group(3)) ? null : m.group(1) + MASK);
        // 이름 목록(["password", "email"])과 구별하려고, 낱말 하나인 값은 두고 숫자·기호가 섞인 값만
        t = replace(PAIR, t, m -> keep(m.group(2), m.group(3)) || wordOnly(m.group(3)) ? null : m.group(1) + MASK);
        t = replace(KOREAN, t, m -> reference(m.group(2)) || wordOnly(m.group(2)) ? null : m.group(1) + MASK);
        return t;
    }

    // ------------------------------------------------------------ 파일 종류에 따라 다르게 보는 규칙

    private enum Where { PROSE, CODE, CONFIG }

    /** key = value 형태. diff 의 파일 이름으로 설정 파일·코드를 구별한다. diff 밖(메시지·요약·질문)은 글로 본다 */
    private static String byFile(String text) {
        StringBuilder out = new StringBuilder(text.length());
        Where where = Where.PROSE;
        int from = 0;
        while (from <= text.length()) {
            int nl = text.indexOf('\n', from);
            String line = text.substring(from, nl < 0 ? text.length() : nl);
            Matcher f = line.startsWith("diff --git ") ? DIFF_FILE.matcher(line) : null;
            if (f != null && f.matches()) {
                where = CONFIG_FILE.matcher(f.group(1)).matches() ? Where.CONFIG : Where.CODE;
            }
            out.append(assignments(line, where));
            if (nl < 0) break;
            out.append('\n');
            from = nl + 1;
        }
        return out.toString();
    }

    private static String assignments(String line, Where where) {
        if (where == Where.CONFIG) {
            Matcher c = CONFIG_LINE.matcher(line);
            if (c.matches()) return keep(c.group(2), c.group(3)) ? line : c.group(1) + MASK + c.group(4);
        }
        return replace(ASSIGNMENT, line, m -> {
            String name = m.group(2), value = m.group(4);
            if (keep(name, value)) return null;
            boolean quoted = value.startsWith("\"") || value.startsWith("'");
            if (!quoted) {
                // 짧은 값은 비밀번호라고 적힌 이름일 때만 (tokenCount = 1024 같은 코드를 두려고)
                if (value.length() < 6 && !PASSWORD_NAME.matcher(name).matches()) return null;
                // 따옴표 없는 낱말은 코드에서는 변수다 (tokenExpired = isExpired(t)). 글에서는 password=qwerty 처럼 붙여 쓴 것만 값으로 본다
                boolean word = IDENTIFIER.matcher(value).matches();
                if (word && !(where == Where.PROSE && "=".equals(m.group(3)) && PASSWORD_NAME.matcher(name).matches())) return null;
            }
            return m.group(1) + MASK;
        });
    }

    // ------------------------------------------------------------ 가리지 않는 값

    private static boolean keep(String name, String value) {
        String v = COMMENT.matcher(value).replaceFirst("");
        return reference(value) || NOT_A_VALUE.matcher(v).matches() || name.equals("PWD") // $PWD: 지금 폴더
                || (LIFETIME.matcher(name).matches() && LIFETIME_VALUE.matcher(v).matches())
                || (TOKEN_COUNT.matcher(name).matches() && ATTRIBUTE_VALUE.matcher(v).matches())
                || (ATTRIBUTE_NAME.matcher(name).matches() && ATTRIBUTE_VALUE.matcher(v).matches());
    }

    /** 다른 곳의 값을 가리키거나 이미 가린 것 */
    private static boolean reference(String value) {
        return value.contains("${") || value.contains("#{") || value.contains("{{") || value.contains("$(") || value.contains("\" +") || value.contains("' +") || value.contains(MASK)
                || value.contains("비밀값 가림");
    }

    private static boolean wordOnly(String value) {
        return value.chars().noneMatch(c -> (c >= '0' && c <= '9') || "!@#$%^&*+=?~".indexOf(c) >= 0);
    }

    /** 낱말이 아니라 임의의 글자처럼 보이는지: 숫자·= 가 있거나 대소문자가 섞임 ("bearer authentication" 은 아님) */
    private static boolean randomLooking(String v) {
        return v.chars().anyMatch(c -> (c >= '0' && c <= '9') || c == '=')
                || (!v.equals(v.toLowerCase(Locale.ROOT)) && !v.substring(1).equals(v.substring(1).toLowerCase(Locale.ROOT)) && v.length() >= 20);
    }

    private static boolean luhn(String card) {
        String d = card.replace("-", "");
        int sum = 0;
        for (int i = 0; i < d.length(); i++) {
            int n = d.charAt(d.length() - 1 - i) - '0';
            if (i % 2 != 0) n = n * 2 > 9 ? n * 2 - 9 : n * 2;
            sum += n;
        }
        return sum % 10 == 0;
    }

    private interface Rule {
        /** 바꿀 글. 그대로 두려면 null */
        String apply(Matcher m);
    }

    private static String replace(Pattern p, String text, Rule rule) {
        Matcher m = p.matcher(text);
        if (!m.find()) return text;
        StringBuilder sb = new StringBuilder(text.length());
        do {
            String r = rule.apply(m);
            m.appendReplacement(sb, Matcher.quoteReplacement(r == null ? m.group() : r));
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }
}
