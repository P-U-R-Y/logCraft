package dev.logcraft.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExportGitErrorTest {

    private static final String REJECTED = "git push 실패: To github.com:me/log.git ! [rejected] main -> main (fetch first) "
            + "error: failed to push some refs hint: Updates were rejected because the remote contains work that you do not";

    @Test
    void rejectedPushIsRecognisedAndExplained() {
        assertTrue(ExportService.isBehind(REJECTED));
        String m = ExportService.explainGitError(REJECTED, "C:\\career-log");
        assertTrue(m.startsWith("원격 저장소에 이 PC에 없는 커밋이 있어"), m);
        assertTrue(m.contains("C:\\career-log"));
    }

    @Test
    void permissionAndNetworkErrorsGetGuidance() {
        assertTrue(ExportService.explainGitError("git push 실패: ERROR: Permission to me/log.git denied to deploy key", null).contains("push 권한")
                || ExportService.explainGitError("Permission denied (publickey).", null).contains("push 권한"));
        assertTrue(ExportService.explainGitError("ssh: Could not resolve host: github.com", null).contains("네트워크"));
        assertEquals("다른 오류", ExportService.explainGitError("다른 오류", null));
        assertTrue(ExportService.explainGitError("fatal: could not read Username for 'https://github.com': terminal prompts disabled", "C:\\career-log")
                .startsWith("원격 저장소가 로그인을 요구합니다"));
        assertTrue(ExportService.explainGitError("Host key verification failed.\nfatal: Could not read from remote repository.", null)
                .contains("호스트 키"));
    }
}
