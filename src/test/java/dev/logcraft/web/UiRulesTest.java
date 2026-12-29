package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.LlmRouter;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 화면의 이름과 칸 규칙 (docs/ARCHITECTURE.md '화면의 이름과 칸') */
class UiRulesTest {

    static final Path RES = Path.of("src/main/resources");

    static List<String> find(String regex) throws Exception {
        Pattern p = Pattern.compile(regex);
        List<String> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(RES.resolve("templates"))) {
            for (Path f : files.sorted().toList()) {
                int n = 0;
                for (String line : Files.readAllLines(f)) {
                    n++;
                    if (p.matcher(line).find()) out.add(f.getFileName() + ":" + n + " " + line.trim());
                }
            }
        }
        return out;
    }

    @Test
    void 한_가지를_두_이름으로_부르지_않는다() throws Exception {
        assertThat(find("LLM|백필|대체됨|문장 초안|내보내기에 포함|내보내기 가능")).isEmpty();
        assertThat(find("\\b(AI|PC|DB|logCraft) (을|를|가|은|는|의|에|로|도)[ .,<]")).as("조사는 붙여 쓴다").isEmpty();
    }

    @Test
    void 코드_값을_그대로_보여_주지_않는다() throws Exception {
        assertThat(find("\\[e\\]")).as("SpEL 의 map[e] 는 변수 e 가 아니라 'e' 라는 키를 찾는다. map.get(e) 로 쓴다").isEmpty();
        assertThat(LlmRouter.LABELS.keySet()).containsAll(RuntimeConfig.ENGINES);
        Views v = new Views(null);
        assertThat(List.of(v.model("claude-cli"), v.model("claude-cli:sonnet"), v.model("claude-sonnet-5"))).containsExactly("Claude Code", "Claude Code · sonnet", "claude-sonnet-5");
        assertThat(Stream.of("PUSHED", "COMMITTED", "NO_CHANGE", "FAILED").map(v::exportLabel)).containsExactly("올림", "커밋만 함", "바뀐 것 없음", "실패");
    }

    @Test
    void 격자는_안에_든_글자만큼_늘어나지_않는다() throws Exception {
        String css = Files.readString(RES.resolve("static/app.css")).replaceAll("(?s)/\\*.*?\\*/", "");
        assertThat(css.lines().filter(l -> l.contains("grid-template-columns")).filter(l -> l.replace("minmax(0, 1fr)", "").contains("1fr"))).isEmpty();
    }

    /** 화면 읽기 프로그램이 읽을 이름. 쓰면 사라지는 placeholder 와 title, 설명인 aria-describedby 는 이름으로 치지 않는다 */
    @Test
    void 설정_화면의_칸과_버튼에는_읽을_이름이_있다() throws Exception {
        String html = Files.readString(RES.resolve("templates/settings.html")).replaceAll("(?s)<!--.*?-->", "");
        String attrs = "((?:[^>\"]|\"[^\"]*\")*+)>";
        List<String> ids = all(html, "\\sid=\"([^\"]+)\"");
        assertThat(ids).doesNotHaveDuplicates();
        assertThat(ids).as("가리키는 id 가 화면에 있어야 한다").containsAll(all(html, "\\sfor=\"([^\"]+)\""));
        for (String refs : all(html, "\\saria-(?:labelledby|describedby)=\"([^\"]+)\"")) assertThat(ids).contains(refs.split(" "));

        List<String> labelled = new ArrayList<>();
        List<int[]> wraps = new ArrayList<>();
        Matcher label = Pattern.compile("(?s)<label\\b" + attrs + "(.*?)</label>").matcher(html);
        while (label.find()) {
            if (label.group(2).replaceAll("<" + attrs, "").isBlank()) continue;
            labelled.addAll(all(label.group(1), "\\sfor=\"([^\"]+)\""));
            wraps.add(new int[]{label.start(), label.end()});
        }

        List<String> nameless = new ArrayList<>();
        int seen = 0;
        Matcher field = Pattern.compile("(?s)<(input|select|textarea|button)\\b" + attrs).matcher(html);
        while (field.find()) {
            String a = field.group(2);
            if (a.contains("type=\"hidden\"")) continue;
            seen++;
            int at = field.start();
            boolean named = Pattern.compile("\\saria-label(ledby)?=\"[^\"]+\"|\\sth:attr=\"aria-label=").matcher(a).find()
                    || all(a, "\\sid=\"([^\"]+)\"").stream().anyMatch(labelled::contains)
                    || wraps.stream().anyMatch(w -> w[0] < at && at < w[1]);
            if (!named && field.group(1).equals("button")) {
                String text = html.substring(field.end(), html.indexOf("</button>", field.end()));
                named = a.contains("th:text=") || !text.replaceAll("<" + attrs, "").isBlank();
            }
            if (!named) nameless.add(html.substring(0, at).lines().count() + "번째 줄 " + field.group());
        }
        assertThat(seen).isGreaterThan(30);
        assertThat(nameless).isEmpty();
    }

    /** 목록의 줄마다 있는 버튼이 모두 '삭제'로만, 칸이 모두 '표시 이름'으로만 읽히면 어느 줄의 것인지 알 수 없다 */
    @Test
    void 목록의_버튼과_칸은_어느_항목의_것인지_읽힌다() throws Exception {
        String row = "<tr th:each=\"r, st : ${rows}\" th:with=\"who=${r.name}\"><td>%s</td></tr>";
        for (String bad : List.of("<button>삭제</button>", "<button title=\"지우기\">삭제</button>", "<button th:text=\"${r.on} ? '끄기' : '켜기'\"></button>",
                "<button th:attr=\"aria-label=${r.on} ? '끄기' : '켜기'\">${r.name}</button>", "<summary>자세히</summary>", "<a class=\"btn small\" th:href=\"${r.url}\">보기</a>",
                "<i th:each=\"x : ${r.list}\"><button th:text=\"${r.name}\"></button></i>",
                "<input type=\"checkbox\" name=\"ids\" th:value=\"${r.id}\">", "<label>이름</label><input type=\"text\" th:value=\"${r.name}\">", "<input type=\"date\" aria-label=\"날짜\">",
                "<label><input type=\"checkbox\" th:value=\"${r.id}\"> 모름</label>", "<label th:text=\"${r.name}\"></label><textarea th:text=\"${r.name}\"></textarea>",
                "<label th:for=\"'b' + ${r.id}\" th:text=\"${r.name}\"></label><select th:id=\"'a' + ${r.id}\"></select>")) {
            assertThat(sameInEveryRow(row.formatted(bad))).as(bad).hasSize(1);
        }
        for (String good : List.of("<button th:attr=\"aria-label=${r.name} + ' 삭제'\">삭제</button>", "<button th:attr=\"data-id=${r.id},aria-label=${who} + ' 삭제'\">삭제</button>",
                "<button th:text=\"${r.name}\"></button>", "<button>+ <span th:text=\"${r.name}\"></span></button>",
                "<input type=\"hidden\" name=\"id\" th:value=\"${r.id}\">", "<input type=\"text\" th:attr=\"aria-label=${who} + ' 이름'\">",
                "<label><input type=\"checkbox\"> <span th:text=\"${r.name}\"></span></label>",
                "<label th:for=\"'a' + ${r.id}\" th:text=\"${r.name}\"></label><textarea th:id=\"'a' + ${r.id}\"></textarea>")) {
            assertThat(sameInEveryRow(row.formatted(good))).as(good).isEmpty();
        }

        List<String> same = new ArrayList<>();
        try (Stream<Path> files = Files.list(RES.resolve("templates"))) {
            for (Path f : files.sorted().toList()) {
                for (String s : sameInEveryRow(Files.readString(f))) same.add(f.getFileName() + ":" + s);
            }
        }
        assertThat(same).isEmpty();

        // app.js 가 그리는 목록 (진행 알림)
        List<String> made = all(Files.readString(RES.resolve("static/app.js")), "(<button\\b.*)");
        assertThat(made).isNotEmpty().allMatch(l -> l.matches(".*aria-label=\"' \\+ esc\\(.*"));
    }

    /** 가장 안쪽 반복 변수의 값이 이름에 들어가지 않는 버튼과 입력칸. 조건(? 앞)으로만 쓴 것은 줄마다 달라지지 않으므로 치지 않는다 */
    static List<String> sameInEveryRow(String html) {
        // 줄 번호가 어긋나지 않게 주석은 같은 길이의 빈칸으로 바꾼다
        html = Pattern.compile("(?s)<!--.*?-->").matcher(html).replaceAll(m -> m.group().replaceAll("[^\n]", " "));
        List<String> out = new ArrayList<>();
        java.util.ArrayDeque<String[]> open = new java.util.ArrayDeque<>();   // 태그 이름, 반복 변수 (반복이 아니면 null)
        Matcher tag = Pattern.compile("<(/?)([a-zA-Z][\\w:-]*)((?:[^>\"]|\"[^\"]*\")*+)>").matcher(html);
        while (tag.find()) {
            String name = tag.group(2), a = tag.group(3);
            if (!tag.group(1).isEmpty()) {
                while (!open.isEmpty() && !open.pop()[0].equals(name)) { /* 닫지 않은 태그 */ }
                continue;
            }
            String vars = null;
            List<String> each = all(a, "\\sth:each=\"\\s*([^:\"]+?)\\s*:");
            if (!each.isEmpty()) {
                vars = each.get(0).replaceAll("\\s*,\\s*", "|");
                for (String with : all(a, "\\sth:with=\"([^\"]*)\"")) vars += "|" + String.join("|", all(with, "(\\w+)="));
            }
            if (!name.matches("input|br|hr|img|meta|link|col|wbr") && !a.endsWith("/")) open.push(new String[]{name, vars});
            boolean field = name.matches("input|select|textarea") && !a.contains("type=\"hidden\"");
            if (!field && !name.matches("button|summary") && !(name.equals("a") && a.matches("(?s).*\\sclass=\"btn\\b.*"))) continue;
            String loop = vars != null ? vars : open.stream().map(o -> o[1]).filter(java.util.Objects::nonNull).findFirst().orElse(null);
            if (loop == null) continue;
            List<String> label = all(a, "\\sth:attr=\"(?:[^\"]*,)?\\s*aria-label=([^\"]*)\"");
            String shown = field ? labelOf(html, tag.start(), a) : label.isEmpty() ? tag.group() + html.substring(tag.end(), html.indexOf("</" + name + ">", tag.end())) : "";
            String read = label.isEmpty() ? String.join(" ", all(shown, "\\sth:text=\"([^\"]*)\"")) : label.get(0);
            String values = String.join(" ", all(read.replaceAll("\\$\\{[^}]*}\\s*\\?(?!:)", ""), "\\$\\{([^}]*)}"));
            if (!Pattern.compile("\\b(" + loop + ")\\b").matcher(values).find()) out.add(html.substring(0, tag.start()).split("\n", -1).length + " " + tag.group());
        }
        return out;
    }

    /** 칸에 이어진 label (감싼 것, 또는 th:for 가 칸의 th:id 와 같은 것). 칸 안에 든 값은 이름이 아니다 */
    static String labelOf(String html, int at, String attrs) {
        List<String> id = all(attrs, "\\sth:id=\"([^\"]*)\"");
        Matcher label = Pattern.compile("(?s)<label\\b((?:[^>\"]|\"[^\"]*\")*+)>.*?</label>").matcher(html);
        StringBuilder out = new StringBuilder();
        while (label.find()) {
            boolean wraps = label.start() < at && at < label.end();
            if (wraps || !id.isEmpty() && all(label.group(1), "\\sth:for=\"([^\"]*)\"").contains(id.get(0))) out.append(label.group());
        }
        return out.toString();
    }

    static List<String> all(String text, String regex) {
        return Pattern.compile(regex).matcher(text).results().map(m -> m.group(1)).toList();
    }
}
