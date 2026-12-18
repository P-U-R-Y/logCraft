package dev.logcraft;

import java.time.LocalTime;
import dev.logcraft.git.ExcludeMatcher;
import dev.logcraft.git.HookInstaller;
import dev.logcraft.llm.ClaudeCliEngine;
import dev.logcraft.service.UsageService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.logcraft.llm.JsonExtractor;
import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** DB 없이 도는 순수 로직 테스트 */
class UnitTests {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void jsonExtractorHandlesFencesAndProse() {
        JsonNode j = JsonExtractor.extract(om, "설명입니다\n```json\n{\"a\":1,\"b\":[\"x\"]}\n```\n끝");
        assertEquals(1, j.get("a").asInt());
        JsonNode k = JsonExtractor.extract(om, "결과: {\"summary\":\"ok\",\"result\":null}");
        assertNull(JsonExtractor.textOrNull(k, "result"));
        assertEquals("ok", JsonExtractor.textOrNull(k, "summary"));
    }

    @Test
    void excludeGlobs() throws Exception {
        var m = ExcludeMatcher.class.getDeclaredMethod("globToRegex", String.class);
        m.setAccessible(true);
        Pattern lock = (Pattern) m.invoke(null, "**/package-lock.json");
        assertTrue(lock.matcher("/package-lock.json").matches());
        assertTrue(lock.matcher("/web/package-lock.json").matches());
        Pattern build = (Pattern) m.invoke(null, "**/build/**");
        assertTrue(build.matcher("/app/build/classes/A.class").matches());
        assertFalse(build.matcher("/src/builder/A.java").matches());
        Pattern min = (Pattern) m.invoke(null, "**/*.min.js");
        assertTrue(min.matcher("/static/js/app.min.js").matches());
        assertFalse(min.matcher("/static/js/app.js").matches());
    }

    @Test
    void hookBlockIsReplacedNotDuplicated() throws Exception {
        var m = HookInstaller.class.getDeclaredMethod("removeBlock", String.class);
        m.setAccessible(true);
        // 예전 이름(career-log-assistant)과 새 이름(logcraft) 블록을 모두 지운다
        String existing = "#!/bin/sh\necho mine\n# >>> career-log-assistant >>>\ncurl ...\n# <<< career-log-assistant <<<\n"
                + "# >>> logcraft >>>\ncurl ...\n# <<< logcraft <<<\necho after\n";
        String rest = (String) m.invoke(null, existing);
        assertEquals("#!/bin/sh\necho mine\necho after\n", rest);
    }

    @Test
    void limitMessagesAreDetected() throws Exception {
        var m = ClaudeCliEngine.class.getDeclaredMethod("looksLikeLimit", String.class);
        m.setAccessible(true);
        assertTrue((boolean) m.invoke(null, "claude 오류: 5-hour limit reached - resets 3pm"));
        assertTrue((boolean) m.invoke(null, "You've hit your weekly limit. It resets Mon at 9:00"));
        assertFalse((boolean) m.invoke(null, "claude 오류: JSON 파싱 실패"));
    }

    @Test
    void quietWindowHandlesMidnight() throws Exception {
        var m = UsageService.class.getDeclaredMethod("inWindow",
                LocalTime.class, LocalTime.class, LocalTime.class);
        m.setAccessible(true);
        var t = LocalTime.class;
        assertTrue((boolean) m.invoke(null, LocalTime.of(10, 0), LocalTime.of(9, 0), LocalTime.of(18, 0)));
        assertFalse((boolean) m.invoke(null, LocalTime.of(18, 0), LocalTime.of(9, 0), LocalTime.of(18, 0)));
        assertTrue((boolean) m.invoke(null, LocalTime.of(23, 30), LocalTime.of(22, 0), LocalTime.of(7, 0)));
        assertFalse((boolean) m.invoke(null, LocalTime.of(12, 0), LocalTime.of(22, 0), LocalTime.of(7, 0)));
    }
}
