package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.LlmRouter;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
}
