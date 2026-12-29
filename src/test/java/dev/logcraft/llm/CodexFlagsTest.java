package dev.logcraft.llm;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.mapper.UsageMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CodexFlagsTest {

    static final String HELP = "--skip-git-repo-check --ephemeral --ignore-user-config --web-search <MODE> --disable <FEATURE>";
    static final String FEATURES = """
            apps                 stable             true
            code_mode            under development  false
            shell_tool           stable             true
            unified_exec         stable             false
            view_image           stable             true
            """;

    @TempDir
    Path dir;

    @Test
    void 명령_실행과_파일_읽기_앱_웹_검색을_끈다() {
        assertEquals(List.of("--sandbox", "read-only", "--skip-git-repo-check", "--ephemeral", "--ignore-user-config",
                        "--web-search", "disabled", "--disable", "shell_tool", "--disable", "unified_exec",
                        "--disable", "view_image", "--disable", "apps"),
                CodexCliEngine.safetyFlagsFor(HELP, FEATURES), "features list 에서 꺼져 있어도 끈다: exec 는 사용자 설정을 무시한다");
    }

    @Test
    void 그_버전이_아는_것만_붙인다() {
        assertEquals(List.of("--sandbox", "read-only", "-c", "web_search=disabled", "--disable", "shell_tool", "--disable", "unified_exec"),
                CodexCliEngine.safetyFlagsFor("--disable <FEATURE>", "shell_tool stable true\nunified_exec experimental false\napps removed false"));
    }

    @Test
    void 명령_실행을_끌_수_없으면_업데이트하라고_한다() {
        for (String features : List.of("", "shell_tool stable true", "unified_exec stable true",
                "shell_tool stable true\nunified_exec removed true")) {
            LlmUnavailableException e = assertThrows(LlmUnavailableException.class, () -> CodexCliEngine.safetyFlagsFor(HELP, features), features);
            assertTrue(e.getMessage().contains("업데이트"), e.getMessage());
        }
        assertThrows(LlmUnavailableException.class, () -> CodexCliEngine.safetyFlagsFor("--ephemeral", FEATURES), "--disable 이 없는 버전");
    }

    @Test
    void 끌_수_없는_버전은_부르지_않고_업데이트하면_바로_부른다() throws IOException {
        CodexCliEngine engine = engine(fakeCodex());
        Files.writeString(dir.resolve("help.txt"), HELP);
        Files.writeString(dir.resolve("features.txt"), "shell_tool stable true\n");
        assertThrows(LlmUnavailableException.class, () -> engine.complete(LlmTask.PING, "지시", "입력"));
        assertFalse(Files.exists(dir.resolve("called.txt")), "exec 를 부르지 않는다");
        assertTrue(engine.unusableReason().contains("업데이트"));

        Files.writeString(dir.resolve("features.txt"), "shell_tool stable true\nunified_exec stable true\n");
        assertThrows(LlmException.class, () -> engine.complete(LlmTask.PING, "지시", "입력"), "가짜는 답을 쓰지 않는다");
        assertFalse(called().contains("view_image"));

        // 앱이 켜진 동안 업데이트되어 새 도구가 생겨도 끈다
        Files.writeString(dir.resolve("features.txt"), FEATURES);
        assertThrows(LlmException.class, () -> engine.complete(LlmTask.PING, "지시", "입력"));
        assertTrue(called().contains("--disable shell_tool --disable unified_exec --disable view_image --disable apps"), called());
        assertNull(engine.unusableReason());
    }

    @Test
    void 기능_목록을_읽지_못하면_부르지_않는다() throws IOException {
        CodexCliEngine engine = engine(fakeCodex());
        Files.writeString(dir.resolve("help.txt"), HELP);   // features.txt 가 없으면 가짜 codex 가 실패한다
        assertThrows(LlmUnavailableException.class, () -> engine.complete(LlmTask.PING, "지시", "입력"));
        assertFalse(Files.exists(dir.resolve("called.txt")));
    }

    private String called() throws IOException {
        return Files.readString(dir.resolve("called.txt"));
    }

    private CodexCliEngine engine(Path codex) throws IOException {
        AppProperties app = new AppProperties(null, null, null,
                new AppProperties.Llm("codex-cli", "codex-cli", null, new AppProperties.CodexCli(codex.toString(), "", 30), null, null), null, null);
        return new CodexCliEngine(app, new RuntimeConfig(app, mock(UsageMapper.class), false), new ObjectMapper());
    }

    /** help.txt 와 features.txt 를 그대로 보여 주고, exec 로 불리면 받은 인자를 called.txt 에 남긴다 */
    private Path fakeCodex() throws IOException {
        if (CliProcess.WINDOWS) {
            return Files.writeString(dir.resolve("codex.cmd"), """
                    @echo off
                    if "%1"=="features" goto features
                    if "%2"=="--help" goto help
                    echo %*> "%~dp0called.txt"
                    exit /b 1
                    :features
                    type "%~dp0features.txt"
                    exit /b %errorlevel%
                    :help
                    type "%~dp0help.txt"
                    exit /b %errorlevel%
                    """.replace("\n", "\r\n"));
        }
        Path sh = Files.writeString(dir.resolve("codex"), """
                #!/bin/sh
                d=$(dirname "$0")
                if [ "$1" = features ]; then exec cat "$d/features.txt"; fi
                if [ "$2" = --help ]; then exec cat "$d/help.txt"; fi
                echo "$*" > "$d/called.txt"
                exit 1
                """);
        assertTrue(sh.toFile().setExecutable(true));
        return sh;
    }
}
