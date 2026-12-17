package dev.logcraft.llm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClaudeIsolationTest {

    @Test
    void addsOnlyFlagsTheInstalledVersionKnows() {
        String newHelp = "--disallowedTools <tools...>\n--strict-mcp-config\n--no-session-persistence\n--disable-slash-commands\n--max-turns <n>";
        assertEquals(List.of("--disallowedTools", "*", "--strict-mcp-config", "--no-session-persistence",
                "--disable-slash-commands", "--max-turns", "2"), ClaudeCliEngine.isolationFlagsFor(newHelp));
        assertEquals(List.of(), ClaudeCliEngine.isolationFlagsFor("Usage: claude [options]"), "모르는 옵션은 붙이지 않음");
    }
}
