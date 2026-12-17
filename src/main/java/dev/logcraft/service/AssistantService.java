package dev.logcraft.service;

import dev.logcraft.domain.AssistantMessage;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.SettingsMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * AI 비서. 대화로 요청하면 쌓인 작업·커밋 요약을 근거로 답한다.
 * 예: "최근 한 달 한 일 요약해줘", "영향이 컸던 작업 3개 골라줘"
 */
@Service
public class AssistantService {

    private static final int MAX_ITEMS = 80;
    private static final int MAX_COMMITS = 60;

    private final WorkItemMapper items;
    private final CommitMapper commits;
    private final SettingsMapper settings;
    private final DocumentService docs;
    private final LlmRouter llm;

    public AssistantService(WorkItemMapper items, CommitMapper commits, SettingsMapper settings,
                            DocumentService docs, LlmRouter llm) {
        this.items = items;
        this.commits = commits;
        this.settings = settings;
        this.docs = docs;
        this.llm = llm;
    }

    public List<AssistantMessage> history() {
        return settings.recentMessages(50);
    }

    public void clear() {
        settings.clearMessages();
    }

    public String ask(String question, LocalDate from, LocalDate to) {
        if (question == null || question.isBlank()) throw new IllegalArgumentException("질문을 입력하세요");
        if (question.length() > 4000) throw new IllegalArgumentException("질문은 4000자 안으로 적어 주세요");
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("기간 시작이 끝보다 늦습니다");
        List<AssistantMessage> recent = settings.recentMessages(6);

        List<WorkItem> ws = items.findInPeriod(from, to, false, false);
        if (ws.size() > MAX_ITEMS) ws = ws.subList(ws.size() - MAX_ITEMS, ws.size());
        List<CommitLog> loose = commits.findUngroupedInPeriod(from, to, MAX_COMMITS);

        StringBuilder sb = new StringBuilder();
        sb.append("# 데이터\n");
        sb.append("조회 기간: ").append(from == null ? "전체" : from + " ~ " + to).append("\n\n");
        sb.append(ws.isEmpty() ? "(작업 없음)\n" : docs.buildInput(ws, false, from, to));
        if (!loose.isEmpty()) {
            sb.append("\n## 아직 작업으로 묶이지 않은 커밋\n");
            for (CommitLog c : loose) {
                sb.append("- 커밋 ").append(c.shortHash()).append(" ").append(c.committedAt.toLocalDate())
                        .append(" [").append(c.repoName).append("] ").append(c.firstLine());
                if (c.summary != null) sb.append(" — ").append(c.summary.replace('\n', ' '));
                if (c.draft != null) sb.append(" / 초안: ").append(c.draft);
                sb.append('\n');
            }
        }
        if (!recent.isEmpty()) {
            sb.append("\n# 이전 대화 (참고)\n");
            for (AssistantMessage m : recent) {
                String c = m.content.length() > 800 ? m.content.substring(0, 800) + "…" : m.content;
                sb.append(m.role.equals("user") ? "사용자: " : "비서: ").append(c).append('\n');
            }
        }
        sb.append("\n# 질문\n").append(question.trim()).append('\n');

        LlmRouter.Result res = llm.complete(LlmTask.ASSISTANT, Prompts.ASSISTANT.text(), sb.toString());
        String answer = res.text().strip();
        // 답을 받은 뒤에 저장한다 (실패한 질문이 기록에 남지 않게)
        settings.addMessage("user", question.trim());
        settings.addMessage("assistant", answer);
        return answer;
    }
}
