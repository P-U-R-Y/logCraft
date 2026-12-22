package dev.logcraft.service;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.ExportLog;
import dev.logcraft.domain.MaskRule;
import dev.logcraft.domain.Repo;
import dev.logcraft.domain.Status;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.mapper.DocumentMapper;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 내보내기 전체 흐름을 실제 git 으로: 로컬 bare 저장소(원격 역할)와 그 clone 두 개(이 PC, 다른 PC).
 * DB 대신 목록을 돌려주는 가짜 매퍼를 쓰고, 정제는 실제 Sanitizer 를 쓴다.
 */
class ExportFlowTest {

    @TempDir Path tmp;
    Path remote, mine, other;
    String savedHome;

    // 내보낼 데이터 (테스트마다 바꾼다)
    final List<WorkItem> exportable = new ArrayList<>();
    final List<Document> documents = new ArrayList<>();
    final List<MaskRule> rules = new ArrayList<>();
    final List<ExportLog> logs = new ArrayList<>();
    final Repo repo = new Repo();

    RuntimeConfig cfg;
    LlmRouter llm;
    final SecurityAudit audit = new SecurityAudit(mock(dev.logcraft.mapper.SecurityEventMapper.class));
    ExportService export;

    static String git(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IllegalStateException(String.join(" ", cmd) + "\n" + out);
        return out;
    }

    static void identity(Path dir) throws Exception {
        git(dir, "config", "user.name", "t");
        git(dir, "config", "user.email", "t@example.invalid");
    }

    @BeforeEach
    void setUp() throws Exception {
        savedHome = System.getProperty("logcraft.home");
        System.setProperty("logcraft.home", tmp.resolve("home").toString());   // 캐시·원본 기록 위치

        remote = tmp.resolve("remote.git");
        git(tmp, "init", "-q", "--bare", "-b", "main", remote.toString());
        mine = tmp.resolve("mine");
        git(tmp, "clone", "-q", remote.toString(), mine.toString());
        identity(mine);
        Files.writeString(mine.resolve("README.md"), "# 직접 쓴 소개\n");
        git(mine, "add", "README.md");
        git(mine, "commit", "-q", "-m", "init");
        git(mine, "push", "-q", "-u", "origin", "main");
        other = tmp.resolve("other");
        git(tmp, "clone", "-q", remote.toString(), other.toString());
        identity(other);

        repo.id = 1L;
        repo.name = "shop";
        repo.localPath = tmp.resolve("work").toString();
        repo.clientName = "ACME";
        repo.projectName = "ACME 주문";
        repo.exportName = "shop-api";
        repo.myRole = "백엔드 (주문·결제)";
        exportable.add(item(1, "주문 목록 성능 개선", "p95 2.1초 → 0.6초"));

        WorkItemMapper items = mock(WorkItemMapper.class);
        when(items.findExportable()).thenAnswer(i -> List.copyOf(exportable));
        NoteMapper notes = mock(NoteMapper.class);
        WorkItemNote n = new WorkItemNote();
        n.question = "CI 시간은?";
        n.answer = "3분";
        n.answeredAt = OffsetDateTime.now();
        when(notes.findByWorkItem(1L)).thenReturn(List.of(n));
        RepoMapper repos = mock(RepoMapper.class);
        when(repos.find(anyLong())).thenReturn(repo);
        when(repos.findAll()).thenReturn(List.of(repo));
        DocumentMapper docs = mock(DocumentMapper.class);
        when(docs.findAll()).thenAnswer(i -> List.copyOf(documents));
        SettingsMapper settings = mock(SettingsMapper.class);
        when(settings.maskRules()).thenAnswer(i -> List.copyOf(rules));
        doAnswer(i -> logs.add(i.getArgument(0))).when(settings).addExportLog(any());
        DocumentTypes types = mock(DocumentTypes.class);
        when(types.list()).thenReturn(List.of(new DocumentTypes.Kind("EVAL", "기간 업무 보고", false, null, null),
                new DocumentTypes.Kind("T7", "주간 보고", false, 7L, "x")));

        cfg = mock(RuntimeConfig.class);
        when(cfg.exportConfigured()).thenReturn(true);
        when(cfg.exportPath()).thenReturn(mine.toString());
        when(cfg.exportPush()).thenReturn(true);
        when(cfg.exportLlmRewrite()).thenReturn(false);
        llm = mock(LlmRouter.class);

        export = new ExportService(types, items, notes, repos, docs, settings, new Sanitizer(repos, settings), llm,
                JsonMapper.builder().build(), new AppProperties(null, null, null, null, null, null), cfg, audit);
    }

    @AfterEach
    void restore() {
        if (savedHome == null) System.clearProperty("logcraft.home");
        else System.setProperty("logcraft.home", savedHome);
    }

    static WorkItem item(long id, String title, String result) {
        WorkItem w = new WorkItem();
        w.id = id;
        w.repositoryId = 1L;
        w.exportName = "shop-api";
        w.title = title;
        w.startedAt = OffsetDateTime.of(2026, 11, 3, 9, 0, 0, 0, ZoneOffset.ofHours(9));
        w.endedAt = OffsetDateTime.of(2026, 12, 1, 18, 0, 0, 0, ZoneOffset.ofHours(9));
        w.problem = "ACME 요청: 목록이 느림";
        w.solution = "복합 인덱스, order_item 조인 정리";
        w.result = result;
        w.techStack = "[\"Spring Boot\",\"PostgreSQL\"]";
        return w;
    }

    static Document doc(long id, String type, String lang, String content) {
        Document d = new Document();
        d.id = id;
        d.type = type;
        d.lang = lang;
        d.periodFrom = LocalDate.of(2026, 11, 1);
        d.periodTo = LocalDate.of(2026, 11, 30);
        d.title = "보고";
        d.contentMd = content;
        d.exportable = true;
        return d;
    }

    String remoteFile(String path) throws Exception {
        return git(remote, "show", "main:" + path);
    }

    List<String> remoteFiles() throws Exception {
        return git(remote, "ls-tree", "-r", "--name-only", "main").lines().toList();
    }

    int remoteCommits() throws Exception {
        return Integer.parseInt(git(remote, "rev-list", "--count", "main").trim());
    }

    @Nested
    @DisplayName("올리기")
    class Push {
        @Test
        void 처음에는_정제본을_만들어_커밋하고_push_한다() throws Exception {
            documents.add(doc(1, "EVAL", "ko", "# 11월 보고\n- ACME 주문 화면 개선, dev@acme.com"));
            documents.add(doc(2, "EVAL", "en", "# Nov report"));
            documents.add(doc(3, "T7", "ko", "# 주간"));

            ExportLog r = export.export();

            assertThat(r.status).as(r.message).isEqualTo(Status.Export.PUSHED);
            assertThat(r.gitCommitHash).isEqualTo(git(remote, "rev-parse", "main").trim());
            assertThat(remoteFiles()).contains("README.md", "projects/shop-api.md", "documents/eval/2026-11-01_2026-11-30.md",
                    "documents/eval/2026-11-01_2026-11-30.en.md", "documents/custom-7/2026-11-01_2026-11-30.md");
            String p = remoteFile("projects/shop-api.md");
            assertThat(p).startsWith("<!-- logCraft가 만든 파일입니다.")
                    .contains("# shop-api", "역할: 백엔드 (주문·결제)", "## 주문 목록 성능 개선", "- 기간: 2026.11 ~ 2026.12",
                            "- 결과: p95 2.1초 → 0.6초", "- 기술: Spring Boot, PostgreSQL", "- 보강: CI 시간은? → 3분")
                    .doesNotContain("ACME", "order_item");
            assertThat(remoteFile("documents/eval/2026-11-01_2026-11-30.md")).doesNotContain("ACME", "acme.com");
            assertThat(git(remote, "log", "-1", "--format=%s", "main")).startsWith("docs: update work log");
            assertThat(logs).hasSize(1);
            assertThat(r.files).contains("projects/shop-api.md");
        }

        @Test
        void 바뀐_것이_없으면_커밋하지_않는다() throws Exception {
            export.export();
            int before = remoteCommits();
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.NO_CHANGE);
            assertThat(remoteCommits()).isEqualTo(before);
        }

        @Test
        void 바뀐_작업만_다시_쓴다() throws Exception {
            export.export();
            exportable.set(0, item(1, "주문 목록 성능 개선", "p95 2.1초 → 0.4초"));
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.PUSHED);
            assertThat(r.message).contains("1개 파일");
            assertThat(remoteFile("projects/shop-api.md")).contains("0.4초").doesNotContain("0.6초");
        }

        @Test
        void push_를_끄면_커밋만_하고_켜면_남은_커밋을_올린다() throws Exception {
            when(cfg.exportPush()).thenReturn(false);
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.COMMITTED);
            assertThat(remoteFiles()).doesNotContain("projects/shop-api.md");

            when(cfg.exportPush()).thenReturn(true);
            r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.PUSHED);
            assertThat(r.message).contains("지난번에 올리지 못한 커밋");
            assertThat(remoteFiles()).contains("projects/shop-api.md");
        }

        @Test
        void 다른_곳에서_올린_커밋을_먼저_받아_합친다() throws Exception {
            export.export();
            git(other, "pull", "-q");
            Files.writeString(other.resolve("README.md"), "# 다른 PC 에서 고친 소개\n");
            git(other, "commit", "-q", "-am", "readme");
            git(other, "push", "-q");

            exportable.set(0, item(1, "주문 목록 성능 개선", "p95 2.1초 → 0.3초"));
            ExportLog r = export.export();
            assertThat(r.status).as(r.message).isEqualTo(Status.Export.PUSHED);
            assertThat(remoteFile("README.md")).contains("다른 PC");
            assertThat(remoteFile("projects/shop-api.md")).contains("0.3초");
        }

        @Test
        void 같은_파일이_서로_다르게_바뀌면_되돌리고_알려_준다() throws Exception {
            export.export();
            // 이 PC: push 를 끈 채 커밋만 (올리지 못한 커밋이 남음)
            when(cfg.exportPush()).thenReturn(false);
            exportable.set(0, item(1, "주문 목록 성능 개선", "이 PC 의 결과"));
            assertThat(export.export().status).isEqualTo(Status.Export.COMMITTED);
            String localHead = git(mine, "rev-parse", "HEAD").trim();
            // 다른 PC: 같은 파일의 같은 줄을 다르게 고쳐 먼저 올림
            git(other, "pull", "-q");
            Path f = other.resolve("projects/shop-api.md");
            Files.writeString(f, Files.readString(f).replace("p95 2.1초 → 0.6초", "다른 PC 의 결과"));
            git(other, "commit", "-q", "-am", "edit");
            git(other, "push", "-q");

            when(cfg.exportPush()).thenReturn(true);
            ExportLog r = export.export();

            assertThat(r.status).isEqualTo(Status.Export.FAILED);
            assertThat(r.message).contains("자동으로 합치지 못했습니다", "되돌렸습니다");
            assertThat(mine.resolve(".git/rebase-merge")).doesNotExist();
            assertThat(mine.resolve(".git/rebase-apply")).doesNotExist();
            assertThat(git(mine, "rev-parse", "HEAD").trim()).isEqualTo(localHead);   // 내 커밋은 그대로
            assertThat(git(mine, "status", "--porcelain").trim()).isEmpty();
        }

        @Test
        void 원격을_따라가지_않는_저장소에_push_하면_무엇을_하면_되는지_알려_준다() throws Exception {
            Path lone = tmp.resolve("lone");
            git(tmp, "init", "-q", "-b", "main", lone.toString());
            identity(lone);
            git(lone, "remote", "add", "origin", remote.toString());
            when(cfg.exportPath()).thenReturn(lone.toString());
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.FAILED);
            assertThat(r.message).contains("git push -u origin");
        }
    }

    @Nested
    @DisplayName("지우기")
    class Delete {
        @Test
        void 내보내기를_끈_작업의_파일은_지우고_직접_쓴_파일과_다른_변경은_건드리지_않는다() throws Exception {
            documents.add(doc(3, "T7", "ko", "# 주간"));
            export.export();
            // 사용자가 관리 폴더에 직접 둔 파일 (표시 줄 없음) 과, 관리 폴더 밖의 커밋하지 않은 변경
            git(mine, "pull", "-q");
            Files.writeString(mine.resolve("projects/notes.md"), "# 직접 쓴 메모\n");
            git(mine, "add", "projects/notes.md");
            git(mine, "commit", "-q", "-m", "my notes");
            Files.writeString(mine.resolve("README.md"), "# 아직 커밋 안 한 수정\n");

            exportable.clear();
            documents.clear();
            ExportLog r = export.export();

            assertThat(r.status).as(r.message).isEqualTo(Status.Export.PUSHED);
            assertThat(r.files).contains("projects/shop-api.md (삭제)", "documents/custom-7/2026-11-01_2026-11-30.md (삭제)");
            assertThat(remoteFiles()).contains("projects/notes.md").doesNotContain("projects/shop-api.md")
                    .noneMatch(p -> p.startsWith("documents/"));
            assertThat(mine.resolve("documents")).doesNotExist();                 // 비어 버린 폴더도
            assertThat(remoteFile("README.md")).contains("직접 쓴 소개");          // 커밋하지 않은 변경은 섞지 않음
            assertThat(git(mine, "status", "--porcelain")).contains("README.md");
        }
    }

    @Nested
    @DisplayName("멈추기")
    class Stop {
        @Test
        void 내보내기_저장소를_정하지_않았으면() {
            when(cfg.exportConfigured()).thenReturn(false);
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.FAILED);
            assertThat(r.message).contains("내보내기 저장소를 먼저 정하세요");
            assertThat(logs).hasSize(1);
        }

        @Test
        void git_저장소가_아니면() throws Exception {
            when(cfg.exportPath()).thenReturn(Files.createDirectories(tmp.resolve("plain")).toString());
            assertThat(export.export().message).contains("git 저장소가 아닙니다");
        }

        @Test
        void 분석_대상_저장소면_무한_반복을_막으려고() {
            repo.localPath = mine.toString();
            assertThat(export.export().message).contains("분석 대상 저장소로 등록돼 있습니다");
        }

        @Test
        void 정제_규칙이_실패하면_아무것도_쓰지_않는다() throws Exception {
            MaskRule bad = new MaskRule();
            bad.pattern = "성능";
            bad.replacement = "$회사";
            bad.isRegex = true;
            rules.add(bad);
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.FAILED);
            assertThat(r.message).contains("정제 규칙을 적용하지 못해 내보내기를 멈췄습니다");
            assertThat(audit.sinceStart(SecurityAudit.Kind.EXPORT_STOPPED)).isEqualTo(1);
            assertThat(mine.resolve("projects")).doesNotExist();
            assertThat(remoteCommits()).isEqualTo(1);
        }

        @Test
        void 이미_내보내는_중이면_기다리지_않고_알려_준다() throws Exception {
            Field f = ExportService.class.getDeclaredField("lock");
            f.setAccessible(true);
            ReentrantLock lock = (ReentrantLock) f.get(export);
            Thread holder = new Thread(lock::lock);
            holder.start();
            holder.join();
            ExportLog r = export.export();
            assertThat(r.status).isEqualTo(Status.Export.FAILED);
            assertThat(r.message).contains("이미 내보내는 중");
            assertThat(logs).isEmpty();
        }
    }

    @Nested
    @DisplayName("LLM 다시 쓰기")
    class LlmRewrite {
        @Test
        void 원본이_그대로면_LLM_을_다시_부르지_않는다() throws Exception {
            when(cfg.exportLlmRewrite()).thenReturn(true);
            when(llm.complete(any(), anyString(), anyString())).thenReturn(new LlmRouter.Result("# shop-api\n일반화한 글", "m"));
            assertThat(export.export().status).isEqualTo(Status.Export.PUSHED);
            assertThat(remoteFile("projects/shop-api.md")).contains("일반화한 글");
            export.export();
            verify(llm, times(1)).complete(any(), anyString(), anyString());
        }

        @Test
        void LLM_이_빈_글을_주면_규칙_정제본을_쓴다() throws Exception {
            when(cfg.exportLlmRewrite()).thenReturn(true);
            when(llm.complete(any(), anyString(), anyString())).thenReturn(new LlmRouter.Result("  ", "m"));
            export.export();
            assertThat(remoteFile("projects/shop-api.md")).contains("## 주문 목록 성능 개선");
        }
    }

    @Nested
    @DisplayName("미리보기")
    class Preview {
        @Test
        void 저장소를_정하지_않았으면_비교하지_않는다() throws Exception {
            when(cfg.exportPath()).thenReturn(null);
            ExportService.ExportPreview p = export.previewSummary();
            assertThat(p.compared()).isFalse();
            assertThat(p.files()).extracting(ExportService.PreviewFile::status).containsOnly(ExportService.PreviewFile.Status.UNKNOWN);
        }

        @Test
        void 새로_생김_바뀜_그대로_지움을_내보내기와_같은_규칙으로() throws Exception {
            documents.add(doc(3, "T7", "ko", "# 주간"));
            ExportService.ExportPreview first = export.previewSummary();
            assertThat(first.counts()).containsEntry("NEW", 2L);
            assertThat(first.changes()).isEqualTo(2);

            export.export();
            assertThat(export.previewSummary().changes()).as("내보낸 직후에는 바뀔 것이 없다").isZero();

            exportable.set(0, item(1, "주문 목록 성능 개선", "p95 2.1초 → 0.4초"));
            documents.clear();
            ExportService.ExportPreview p = export.previewSummary();
            Map<String, ExportService.PreviewFile> byPath = new java.util.HashMap<>();
            p.files().forEach(f -> byPath.put(f.path(), f));
            assertThat(byPath.get("projects/shop-api.md").status()).isEqualTo(ExportService.PreviewFile.Status.CHANGED);
            assertThat(byPath.get("projects/shop-api.md").diff()).containsExactly("- - 결과: p95 2.1초 → 0.6초", "+ - 결과: p95 2.1초 → 0.4초");
            assertThat(byPath.get("documents/custom-7/2026-11-01_2026-11-30.md").status()).isEqualTo(ExportService.PreviewFile.Status.DELETE);
            assertThat(p.changes()).isEqualTo(2);
            verify(llm, never()).complete(any(), anyString(), anyString());
        }

        @Test
        void LLM_다시_쓰기를_켜면_원본_기준으로_비교한다() throws Exception {
            when(cfg.exportLlmRewrite()).thenReturn(true);
            when(llm.complete(any(), anyString(), anyString())).thenReturn(new LlmRouter.Result("# 다시 쓴 글", "m"));
            export.export();
            assertThat(export.previewSummary().counts()).containsEntry("SAME", 1L);
            exportable.set(0, item(1, "주문 목록 성능 개선", "p95 2.1초 → 0.4초"));
            ExportService.PreviewFile f = export.previewChanges().get(0);
            assertThat(f.status()).isEqualTo(ExportService.PreviewFile.Status.CHANGED);
            assertThat(f.diff()).contains("+ - 결과: p95 2.1초 → 0.4초");
        }
    }

    @Nested
    @DisplayName("만들기")
    class Build {
        @Test
        void 같은_종류_기간_언어는_가장_최근_문서_하나만() {
            documents.add(doc(9, "EVAL", "ko", "# 최신"));
            documents.add(doc(8, "EVAL", "ko", "# 예전"));
            assertThat(export.build()).containsEntry("documents/eval/2026-11-01_2026-11-30.md", "# 최신");
        }

        @Test
        void 내보내기로_표시하지_않은_문서는_나가지_않는다() {
            Document hidden = doc(9, "EVAL", "ko", "# 검토 전");
            hidden.exportable = false;
            documents.add(hidden);
            assertThat(export.build()).doesNotContainKey("documents/eval/2026-11-01_2026-11-30.md");
            // 예전 문서를 표시해 두었다면, 새로 만든 문서가 표시 없이 그 자리를 차지하지 않는다
            documents.add(doc(8, "EVAL", "ko", "# 검토한 문서"));
            assertThat(export.build()).containsEntry("documents/eval/2026-11-01_2026-11-30.md", "# 검토한 문서");
        }

        @Test
        void 기간이_없는_문서와_끝나는_날이_없는_작업() {
            Document all = doc(5, "EVAL", null, "# 전체");
            all.periodFrom = null;
            documents.add(all);
            WorkItem w = item(2, "진행 중인 작업", null);
            w.endedAt = null;
            w.techStack = "깨진 값";
            exportable.add(w);
            Map<String, String> b = export.build();
            assertThat(b).containsKey("documents/eval/all.md");
            assertThat(b.get("projects/shop-api.md")).contains("## 진행 중인 작업", "- 기간: 2026.11 ~", "- 기술: -");
        }
    }
}
