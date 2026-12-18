package dev.logcraft.service;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 프롬프트 내용이 바뀌면 버전도 올렸는지 확인한다.
 * 버전이 그대로면 '예전 결과와 새 결과'를 구분할 수 없어, 다시 분석할 대상을 고를 수 없게 된다.
 */
class PromptFingerprintTest {

    @Test
    void everyPromptChangeBumpsItsVersion() throws Exception {
        Properties recorded = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/prompt-fingerprints.properties")) {
            assertNotNull(in, "src/test/resources/prompt-fingerprints.properties 가 없습니다");
            recorded.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        List<String> problems = new ArrayList<>();
        for (Prompts.Prompt p : Prompts.ALL) {
            String now = p.label() + ":" + sha256(Prompts.fingerprintSource(p));
            String before = recorded.getProperty(p.name());
            if (now.equals(before)) continue;
            String recordedVersion = before == null ? null : before.substring(0, before.indexOf(':'));
            if (p.label().equals(recordedVersion)) {
                problems.add(p.name() + ": 내용이 바뀌었는데 버전이 " + p.label() + " 그대로입니다. "
                        + "prompts/" + p.name() + ".md 첫 줄의 version 을 올리세요");
            } else {
                problems.add(p.name() + ": 새 버전의 지문을 기록하세요 -> " + p.name() + "=" + now);
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void documentPromptFillsSpecAndRole() {
        String s = Prompts.document("RESUME", "성능 개선 경험", "English");
        assertTrue(s.contains("이력서 bullet"));
        assertTrue(s.contains("강조할 관점: 성능 개선 경험"));
        assertTrue(s.contains("작성 언어: English"));
        assertTrue(Prompts.document("EVAL", " ", null).contains("강조할 관점: 지정 없음"));
        assertTrue(Prompts.document("EVAL", " ", null).contains("작성 언어: 한국어"));
        assertFalse(s.contains("{{"));
        assertTrue(Prompts.COMMIT_ANALYSIS.text().contains("공통 규칙:"));
    }

    @Test
    void customDocumentUsesNameInstructionAndAudience() {
        String s = Prompts.customDocument("주간 보고", "두 칸으로 짧게", false, "", "日本語");
        assertTrue(s.contains("문서 종류: 주간 보고"));
        assertTrue(s.contains("두 칸으로 짧게"));
        assertTrue(s.contains("조직 안에서 읽는다"));
        assertTrue(s.contains("작성 언어: 日本語"));
        assertTrue(Prompts.customDocument("회고", "x", true, "협업", "한국어").contains("회사 밖의 독자"));
        assertFalse(s.contains("{{"));
    }

    @Test
    void translatePromptKeepsStructureAndEvidence() {
        String s = Prompts.TRANSLATE_DOCUMENT.text().replace("{{language}}", "English");
        assertTrue(s.contains("옮길 언어: English"));
        assertTrue(s.contains("W번호를 그대로"));
        assertTrue(s.contains("공통 규칙:"));
        assertFalse(s.contains("{{"));
    }

    static String sha256(String s) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(h).substring(0, 16);
    }
}
