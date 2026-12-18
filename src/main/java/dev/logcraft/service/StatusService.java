package dev.logcraft.service;

import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.DocumentMapper;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.springframework.stereotype.Service;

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

    public Snapshot snapshot() {
        return new Snapshot(commitCounts(), items.count(null, null), notes.findOpen().size(), repos.findAll().size(),
                docs.count(), usage.automaticCallsToday(), usage.settings().dailyAutoLimit(),
                usage.automaticBlockedReason(), usage.isManuallyPaused(), analysis.isRunning(),
                usage.hasSuccessfulCall(), lastAnalyzedAt());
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
