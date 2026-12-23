package dev.logcraft.demo;

import dev.logcraft.config.AppHome;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.mapper.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 데모 시나리오로 전체 흐름을 한 번에 돌려 본다:
 * git 저장소 → 스캔 → 커밋 분석 → 작업 묶기·요약 → 보강 질문 → 문서 3종 → AI 비서.
 * LLM 대신 DemoEngine 을 쓰므로 네트워크 없이 몇 초 안에 끝난다.
 */
@SpringBootTest(properties = {"app.demo=true", "app.open-browser=false", "app.scan.scan-on-startup=false"})
class DemoScenarioTest {

    static {
        try {
            Path home = Files.createTempDirectory("logcraft-it");
            System.setProperty("logcraft.home", home.toString());
            System.clearProperty("logcraft.db"); // AppHome 이 home 기준으로 다시 정한다
            AppHome.init();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired RepoMapper repos;
    @Autowired CommitMapper commits;
    @Autowired WorkItemMapper items;
    @Autowired NoteMapper notes;
    @Autowired DocumentMapper docs;
    @Autowired SettingsMapper settings;

    @Test
    void demoScenarioRunsThroughEveryStep() {
        assertEquals(1, repos.findAll().size(), "예시 저장소 1개");

        List<CommitLog> all = commits.search(null, null, null, null, null, null, null, 100, 0);
        assertEquals(14, all.size(), "시나리오의 커밋 14개가 모두 수집됨");
        assertTrue(all.stream().allMatch(c -> "DONE".equals(c.summaryStatus)), "모두 분석 완료");
        assertEquals(2, all.stream().filter(c -> "대상 아님".equals(c.resumeValue)).count(), "오타·버전 커밋은 '대상 아님'");
        assertTrue(all.stream().filter(c -> c.message.startsWith("perf(order): 주문 목록 조회에")).findFirst()
                .orElseThrow().draft.contains("0.6초"), "커밋 메시지의 수치가 문장 초안에 남음");

        List<WorkItem> ws = items.listPage(null, null, null, 100, 0);
        Map<String, Integer> byTitle = ws.stream().collect(Collectors.toMap(w -> w.title, w -> w.commitCount));
        assertEquals(Map.of("주문 목록 조회 성능 개선", 3, "결제 대행사 웹훅 연동", 4, "배송 상태 알림", 3,
                "CI 파이프라인과 결제 테스트 보강", 2), byTitle, "같은 목적의 커밋이 작업으로 묶임");
        assertEquals(2, ws.stream().filter(WorkItem::isConfirmed).count(), "시나리오대로 2개 확정");

        assertEquals(4, notes.findOpen().size(), "보강 질문 6개 중 시나리오에서 답한 2개를 뺀 4개가 남음");

        List<Document> ds = docs.findAll();
        assertEquals(3, ds.size(), "기본 종류 2개 + 사용자 정의 종류 1개");
        assertTrue(ds.stream().allMatch(d -> d.contentMd.contains("(근거: W")), "모든 문서에 근거 작업 표시");
        assertTrue(ds.stream().anyMatch(d -> "월간 보고".equals(d.typeLabel)), "사용자 정의 종류 이름이 남음");

        assertEquals(2, settings.recentMessages(10).size(), "AI 비서 질문과 답");
    }
}
