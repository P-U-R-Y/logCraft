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

    static List<String> all(String text, String regex) {
        return Pattern.compile(regex).matcher(text).results().map(m -> m.group(1)).toList();
    }
}
