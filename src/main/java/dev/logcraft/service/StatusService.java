package dev.logcraft.service;

import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.DocumentMapper;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.springframework.stereotype.Service;

import dev.logcraft.domain.Status;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * '지금 상태' 숫자를 한곳에서 센다. 홈 화면, 사용량 화면, /api/status(화면이 주기적으로 묻는 값)가
 * 같은 값을 따로 계산하던 것을 모았다.
 */
@Service
public class StatusService {

    private static final DateTimeFormatter LAST_ANALYZED = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final CommitMapper commits;
    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final RepoMapper repos;
    private final DocumentMapper docs;
    private final UsageService usage;
    private final AnalysisService analysis;

    public StatusService(CommitMapper commits, WorkItemMapper items, NoteMapper notes, RepoMapper repos,
                         DocumentMapper docs, UsageService usage, AnalysisService analysis) {
        this.commits = commits;
        this.items = items;
        this.notes = notes;
        this.repos = repos;
        this.docs = docs;
        this.usage = usage;
        this.analysis = analysis;
    }

    /**
     * @param commitCounts 분석 상태별 커밋 수 (DONE·PENDING·FAILED…)
     * @param lastAnalyzedAt 마지막으로 분석을 마친 시각 ("12-18 09:40"), 없으면 빈 글자
     */
    public record Snapshot(Map<String, Long> commitCounts, long items, int openQuestions, int repoCount, long docCount,
                           int autoToday, int autoLimit, String autoBlocked, boolean paused, boolean analyzing,
                           boolean llmOk, String lastAnalyzedAt) {
        public long count(String status) {
            return commitCounts.getOrDefault(status, 0L);
        }
    }

    /**
     * 자동 분석이 지금 어떤지 한 줄로. 버튼(누르면 할 일)과 섞이지 않게 상태만 말한다.
     * @param level ok(정상) / run(일하는 중) / wait(기다리면 풀림) / stop(사용자가 볼 것)
     */
    public record AutoState(String level, String label, String detail) {}

    public AutoState autoState(Snapshot s) {
        if (s.repoCount() == 0) return new AutoState("wait", "저장소 없음", "저장소를 등록하면 알아서 시작합니다");
        String error = analysis.lastEngineError();
        if (error != null) return new AutoState("stop", "멈춤", "AI 를 부를 수 없습니다. 고치면 1분 안에 알아서 이어갑니다");
        if (s.paused()) return new AutoState("wait", "오늘은 쉼", "내일 0시에 알아서 다시 시작합니다");
        if (s.autoBlocked() != null) return new AutoState("wait", "쉬는 중", s.autoBlocked());
        Instant retry = analysis.waitingForNetworkUntil();
        if (retry != null) {
            return new AutoState("wait", "연결 기다리는 중", "인터넷이나 AI 서비스에 연결되지 않습니다. "
                    + LocalTime.ofInstant(retry, ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm")) + "에 다시 시도합니다");
        }
        long pending = s.count(Status.Commit.PENDING);
        if (s.analyzing()) return new AutoState("run", "분석하는 중", "남은 커밋 " + pending + "개");
        if (pending > 0) return new AutoState("run", "켜짐", "커밋 " + pending + "개를 차례로 분석합니다");
        return new AutoState("ok", "켜짐", "모두 분석했습니다. 새 커밋을 기다립니다");
    }

    public Snapshot snapshot() {
        return new Snapshot(commitCounts(), items.count(null, null), notes.findOpen().size(), repos.findAll().size(),
                docs.count(), usage.automaticCallsToday(), usage.settings().dailyAutoLimit(),
                usage.automaticBlockedReason(), usage.isManuallyPaused(), analysis.isRunning(),
                usage.hasSuccessfulCall(), lastAnalyzedAt());
    }

    /** 확인을 기다리는 초안 작업 수 */
    public long draftItems() {
        return items.count(null, Status.Work.DRAFT);
    }

    public Map<String, Long> commitCounts() {
        Map<String, Long> counts = new HashMap<>();
        for (Map<String, Object> row : commits.countByStatus()) {
            counts.put(String.valueOf(row.get("status")), ((Number) row.get("cnt")).longValue());
        }
        return counts;
    }

    private String lastAnalyzedAt() {
        OffsetDateTime last = commits.lastAnalyzedAt();
        return last == null ? "" : last.atZoneSameInstant(ZoneId.systemDefault()).format(LAST_ANALYZED);
    }
}
