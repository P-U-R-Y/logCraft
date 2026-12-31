package dev.logcraft.service;

import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.Repo;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.llm.LlmException;
import dev.logcraft.llm.LlmRateLimitException;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.DocTemplateMapper;
import dev.logcraft.mapper.DocumentMapper;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 1년치처럼 작업이 많은 문서: 빠짐없이 넘기고, 무엇을 하는지와 실패했을 때 할 일을 알린다 */
class LongDocumentTest {

    static final LocalDate FROM = LocalDate.of(2026, 1, 1), TO = LocalDate.of(2026, 12, 31);

    final WorkItemMapper items = mock(WorkItemMapper.class);
    final CommitMapper commits = mock(CommitMapper.class);
    final NoteMapper notes = mock(NoteMapper.class);
    final RepoMapper repos = mock(RepoMapper.class);
    final DocumentMapper docs = mock(DocumentMapper.class);
    final LlmRouter llm = mock(LlmRouter.class);
    final List<String> shown = new ArrayList<>();
    DocumentService service;

    @BeforeEach
    void setUp() {
        service = new DocumentService(new DocumentTypes(mock(DocTemplateMapper.class)), items, commits, notes, repos,
                docs, llm, JsonMapper.builder().build());
        doAnswer(a -> {
            a.<Document>getArgument(0).id = 1L;
            return null;
        }).when(docs).insert(any());
        Repo r = new Repo();
        r.name = r.exportName = "shop";
        when(repos.find(anyLong())).thenReturn(r);
        CommitLog c = new CommitLog();
        c.draft = "초안 " + "라".repeat(100);
        when(commits.findByWorkItem(anyLong())).thenReturn(List.of(c, c, c));
        WorkItemNote n = new WorkItemNote();
        n.question = "전후 수치는?";
        n.answer = "3초에서 1초";
        when(notes.findByWorkItem(anyLong())).thenReturn(List.of(n));
        when(llm.complete(any(), any(), any())).thenReturn(new LlmRouter.Result("# 올해 한 일\n- 한 일 (근거: W1)", "m"));
    }

    List<WorkItem> work(int count) {
        List<WorkItem> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            WorkItem w = new WorkItem();
            w.id = (long) i;
            w.repositoryId = 1L;
            w.title = "작업 " + i;
            w.status = "CONFIRMED";
            w.impact = "중";
            w.problem = "문제" + i + " " + "가".repeat(220);
            w.solution = "해결" + i + " " + "나".repeat(100);
            w.result = "결과" + i + " " + "다".repeat(50);
            w.startedAt = w.endedAt = OffsetDateTime.of(2026, 3, 1, 9, 0, 0, 0, ZoneOffset.ofHours(9));
            out.add(w);
        }
        return out;
    }

    Document generate(int count) {
        when(items.findInPeriod(any(), any(), anyBoolean(), anyBoolean())).thenReturn(work(count));
        return service.generate("REPORT", "", FROM, TO, false, false, "ko", shown::add);
    }

    String sent() {
        ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
        verify(llm).complete(any(), any(), input.capture());
        return input.getValue();
    }

    @Test
    void everyItemIsSentAndTheCountIsShown() {
        generate(250);
        String input = sent();
        for (int i = 1; i <= 250; i++) assertThat(input).contains("## [W" + i + "] ", "문제" + i + " ", "결과" + i + " ");
        assertThat(shown).containsExactly("작업 250개로 문서를 쓰고 있습니다");
    }

    @Test
    void reportNeverLeavesWorkOut() {
        when(llm.complete(any(), any(), any())).thenReturn(new LlmRouter.Result("# 업무 보고\n\n## 핵심 성과\n- 한 일 (근거: W1, W2)\n\n## 별첨. 상세 내역\n- 그 밖 (근거: W3)", "m"));
        Document d = generate(6);
        assertThat(d.contentMd).startsWith("# 업무 보고").endsWith("### 그 밖의 작업\n- 작업 4 (근거: W4)\n- 작업 5 (근거: W5)\n- 작업 6 (근거: W6)");
        for (long id = 1; id <= 6; id++) verify(docs).insertSource(1L, id);
    }

    @Test
    void blanksToFillInAreFound() {
        assertThat(DocumentService.blanks("- 응답 [전] → [후]\n- [다음 기간에 새로 할 일]\n- 규모 [ ]건")).containsExactly("[전]", "[후]", "[다음 기간에 새로 할 일]", "[ ]");
        assertThat(DocumentService.blanks("- [ ] 할 일\n- [x] 한 일\n[링크](https://a.b) ![그림](a.png) [글][1]\n\n[1]: https://a.b")).isEmpty();
        assertThat(DocumentService.blanks(null)).isEmpty();
    }

    @Test
    void nothingIsAddedWhenAllWorkIsThere() {
        String all = "# 업무 보고\n- 한 일 (근거: W1, W2)\n- 또 한 일 (근거: W3)";
        when(llm.complete(any(), any(), any())).thenReturn(new LlmRouter.Result(all, "m"));
        assertThat(generate(3).contentMd).isEqualTo(all);
    }

    @Test
    void failureSaysHowToMakeItSmaller() {
        when(llm.complete(any(), any(), any())).thenThrow(new LlmException("claude 응답 시간 초과 (300초)"));
        assertThatThrownBy(() -> generate(300)).isInstanceOf(LlmException.class)
                .hasMessageContaining("응답 시간 초과").hasMessageContaining("작업 300개").hasMessageContaining("기간을 나누거나");
    }

    @Test
    void waitingProblemsKeepTheirKind() {
        when(llm.complete(any(), any(), any())).thenThrow(new LlmRateLimitException("usage limit reached"));
        assertThatThrownBy(() -> generate(5)).isInstanceOf(LlmRateLimitException.class).hasMessage("usage limit reached");
    }
}
