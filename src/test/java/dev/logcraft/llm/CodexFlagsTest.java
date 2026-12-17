package dev.logcraft.llm;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CodexFlagsTest {

    @Test
    void alwaysReadOnlyAndOnlyKnownFlags() {
        assertEquals(List.of("--sandbox", "read-only", "--skip-git-repo-check", "--ephemeral", "--ignore-user-config"),
                CodexCliEngine.safetyFlagsFor("--skip-git-repo-check --ephemeral --ignore-user-config"));
        assertEquals(List.of("--sandbox", "read-only"), CodexCliEngine.safetyFlagsFor("old version"), "읽기 전용은 항상");
    }
}
