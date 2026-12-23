package dev.logcraft.service;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.LocalOffsetDateTimeTypeHandler;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.Repo;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.git.ExcludeMatcher;
import dev.logcraft.git.GitScanner;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.DocumentMapper;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 직접 확정·답변·수정한 작업은 커밋이 어떻게 바뀌어도 말없이 사라지지 않는다.
 * 실제 git 저장소(amend·rebase·squash)와 실제 DB(H2 + 마이그레이션)로 스캔까지 돌린다.
 */
class KeepUserWorkTest {

    @TempDir Path tmp;
    Path work;
    DriverManagerDataSource ds;
    SqlSession session;
    CommitMapper commits;
    WorkItemMapper items;
    NoteMapper notes;
    DocumentMapper docs;
    ScanService scan;
    WorkItemService service;
    long repoId;
    int minute;

    @BeforeEach
    void setUp() throws Exception {
        ds = DbLifecycleTest.ds(tmp.resolve("db").resolve("logcraft"));
        DbLifecycleTest.flyway(ds, null).migrate();
        Configuration c = new Configuration(new Environment("t", new JdbcTransactionFactory(), ds));
        c.setMapUnderscoreToCamelCase(true);
        c.getTypeHandlerRegistry().register(LocalOffsetDateTimeTypeHandler.class);
        for (Class<?> m : List.of(CommitMapper.class, WorkItemMapper.class, NoteMapper.class, DocumentMapper.class,
                RepoMapper.class, SettingsMapper.class, dev.logcraft.mapper.EffectMapper.class)) c.addMapper(m);
        session = new SqlSessionFactoryBuilder().build(c).openSession(true);
        commits = session.getMapper(CommitMapper.class);
        items = session.getMapper(WorkItemMapper.class);
        notes = session.getMapper(NoteMapper.class);
        docs = session.getMapper(DocumentMapper.class);
        RepoMapper repos = session.getMapper(RepoMapper.class);
        SettingsMapper settings = session.getMapper(SettingsMapper.class);

        AppProperties app = new AppProperties(null, null, new AppProperties.Diff(12000, 3000, List.of("**/*.lock")), null, null, null);
        scan = new ScanService(new CommitReplacement(commits, items), repos, commits, settings,
                new GitScanner(new ExcludeMatcher(app), JsonMapper.builder().build(), app), null, app, null, null);
        service = new WorkItemService(items, commits, notes, null, null, new DataSourceTransactionManager(ds),
                new EffectRecorder(session.getMapper(dev.logcraft.mapper.EffectMapper.class)));

        work = Files.createDirectories(tmp.resolve("work"));
        git("init", "-q", "-b", "main");
        git("config", "user.name", "me");
        git("config", "user.email", "me@example.com");
        commit("init", "README.md");
        settings.addAuthorEmail("me@example.com");
        Repo r = new Repo();
        r.name = "shop";
        r.localPath = work.toString();
        r.exportName = "shop";
        repos.insert(r);
        repoId = r.id;
        git("checkout", "-q", "-b", "feat");
    }

    @AfterEach
    void tearDown() {
        session.close();
        new JdbcTemplate(ds).execute("SHUTDOWN");
    }

    String git(String... args) throws Exception {
        return ExportFlowTest.git(work, args);
    }

    /** 커밋마다 작성 시각을 1분씩 다르게 (실제 커밋처럼) */
    String commit(String message, String file) throws Exception {
        Files.writeString(work.resolve(file), message + "\n");
        git("add", "-A");
        git("commit", "-q", "-m", message, "--date", "2026-12-01T10:%02d:00+09:00".formatted(minute++));
        return git("rev-parse", "HEAD").trim();
    }

    long itemOf(String title, String... hashes) {
        for (String h : hashes) {
            new JdbcTemplate(ds).update("UPDATE commit_log SET summary_status = 'DONE', summary = '요약', analyzed_at = CURRENT_TIMESTAMP WHERE hash = ?", h);
        }
        return service.createItem(repoId, title, List.of(hashes));
    }

    void answer(long item, String text) {
        WorkItemNote n = new WorkItemNote();
        n.workItemId = item;
        n.question = "전후 수치는?";
        notes.insert(n);
        if (text != null) notes.answer(n.id, text);
    }

    /** main 에 squash 로 합치고 브랜치를 지운다 (GitHub 의 Squash and merge 뒤 정리와 같다) */
    String squashMerge(String message) throws Exception {
        git("checkout", "-q", "main");
        git("merge", "-q", "--squash", "feat");
        git("commit", "-q", "-m", message, "--date", "2026-12-02T09:00:00+09:00");
        git("branch", "-q", "-D", "feat");
        return git("rev-parse", "HEAD").trim();
    }

    List<String> hashesOf(long item) {
        return commits.findByWorkItem(item).stream().map(c -> c.hash).toList();
    }

    @Nested
    @DisplayName("squash 병합 뒤 브랜치를 지우면")
    class Squash {
        @Test
        void 확정하고_답한_작업은_내용과_커밋_기록까지_그대로다() throws Exception {
            String a = commit("캐시 추가", "A.java"), b = commit("캐시 만료", "B.java");
            scan.scan(repoId);
            long id = itemOf("캐시 도입", a, b);
            answer(id, "1.8초 → 0.3초");
            service.setConfirmed(id, true);
            WorkItem before = items.find(id);

            String squashed = squashMerge("캐시 도입 (#12)");
            assertThat(scan.scan(repoId).superseded()).isEqualTo(2);

            WorkItem w = items.find(id);
            assertThat(w).isNotNull();
            assertThat(w.isConfirmed()).isTrue();
            assertThat(w.startedAt).isEqualTo(before.startedAt);
            assertThat(w.commitCount).isEqualTo(2);
            assertThat(w.replacedCommits).isEqualTo(2);
            assertThat(notes.findByWorkItem(id)).extracting(n -> n.answer).containsExactly("1.8초 → 0.3초");
            assertThat(commits.find(squashed).workItemId).isNull();   // 새 커밋은 평소처럼 따로 모인다
            // 다시 스캔해도 그대로
            scan.scan(repoId);
            assertThat(hashesOf(id)).containsExactly(a, b);
        }

        @Test
        void 손대지_않은_초안은_예전처럼_정리한다() throws Exception {
            String a = commit("캐시 추가", "A.java");
            scan.scan(repoId);
            long id = itemOf("캐시 도입", a);
            answer(id, null);   // AI 가 만든 질문, 답 없음
            squashMerge("캐시 도입 (#12)");
            scan.scan(repoId);
            assertThat(items.find(id)).isNull();
        }

        @Test
        void 무엇을_직접_했는지에_따라_지킨다() throws Exception {
            String a = commit("a", "A.java"), b = commit("b", "B.java"), c = commit("c", "C.java"), d = commit("d", "D.java");
            scan.scan(repoId);
            long edited = itemOf("고친 작업", a), flagged = itemOf("표시한 작업", b), cited = itemOf("문서 근거", c), draft = itemOf("초안", d);
            WorkItem form = items.find(edited);
            form.result = "직접 쓴 결과";
            service.updateEditable(form);
            service.bulk("export-on", List.of(flagged));
            Document doc = new Document();
            doc.type = "EVAL";
            doc.title = "보고";
            doc.contentMd = "x";
            doc.lang = "ko";
            docs.insert(doc);
            docs.insertSource(doc.id, cited);

            squashMerge("모두 합침 (#13)");
            scan.scan(repoId);
            assertThat(items.find(edited).result).isEqualTo("직접 쓴 결과");
            assertThat(items.find(flagged)).isNotNull();
            assertThat(docs.sourceIds(doc.id)).containsExactly(cited);
            assertThat(items.find(draft)).isNull();
        }

        @Test
        void 새로_생긴_작업과_합치면_직접_확정한_쪽이_남는다() throws Exception {
            String a = commit("캐시 추가", "A.java");
            scan.scan(repoId);
            long mine = itemOf("캐시 도입", a);
            answer(mine, "1.8초 → 0.3초");
            service.setConfirmed(mine, true);
            String squashed = squashMerge("캐시 도입 (#12)");
            scan.scan(repoId);
            long fresh = itemOf("새 초안", squashed);
            assertThat(items.listPage(null, null, null, 10, 0).get(0).id).isEqualTo(fresh);   // 목록에서는 새 초안이 위

            assertThat(service.merge(List.of(fresh, mine))).isEqualTo(mine);
            WorkItem w = items.find(mine);
            assertThat(w.title).isEqualTo("캐시 도입");
            assertThat(w.isConfirmed()).isTrue();
            assertThat(hashesOf(mine)).containsExactly(squashed);   // 사라진 커밋은 빠지고 안내도 없어진다
            assertThat(w.replacedCommits).isZero();
            assertThat(items.find(fresh)).isNull();
        }

        @Test
        void 손댄_작업이_없으면_예전처럼_맨_위로_합친다() throws Exception {
            String a = commit("a", "A.java"), b = commit("b", "B.java");
            scan.scan(repoId);
            long one = itemOf("하나", a), two = itemOf("둘", b);
            assertThat(service.merge(List.of(two, one))).isEqualTo(two);
            assertThat(hashesOf(two)).containsExactly(a, b);
        }
    }

    @Nested
    @DisplayName("커밋 해시만 바뀌면 작업이 새 커밋으로 이어진다")
    class Rewritten {
        @Test
        void rebase() throws Exception {
            String a = commit("캐시 추가", "A.java"), b = commit("캐시 만료", "B.java");
            scan.scan(repoId);
            long id = itemOf("캐시 도입", a, b);   // 손대지 않은 초안도 이어진다
            git("checkout", "-q", "main");
            commit("다른 일", "Z.java");
            git("checkout", "-q", "feat");
            git("rebase", "-q", "main");
            scan.scan(repoId);

            assertThat(hashesOf(id)).hasSize(2).doesNotContain(a, b).contains(git("rev-parse", "HEAD").trim());
            assertThat(items.find(id).replacedCommits).isZero();
        }

        @Test
        void 메시지까지_고친_amend() throws Exception {
            String a = commit("캐시", "A.java");
            scan.scan(repoId);
            long id = itemOf("캐시 도입", a);
            Files.writeString(work.resolve("A.java"), "v2\n");
            git("add", "-A");
            git("commit", "-q", "--amend", "-m", "캐시 추가 (오타 수정)");
            scan.scan(repoId);
            assertThat(hashesOf(id)).containsExactly(git("rev-parse", "HEAD").trim());
        }

        @Test
        void 새_커밋을_먼저_받고_나중에_브랜치를_지워도() throws Exception {
            String a = commit("캐시", "A.java");
            scan.scan(repoId);
            long id = itemOf("캐시 도입", a);
            git("checkout", "-q", "main");
            commit("다른 일", "Z.java");
            git("cherry-pick", a);   // GitHub 의 Rebase and merge 처럼 main 에 새 해시로
            scan.scan(repoId);
            git("branch", "-q", "-D", "feat");
            scan.scan(repoId);
            assertThat(hashesOf(id)).containsExactly(git("rev-parse", "HEAD").trim());
        }

        @Test
        void 이미_다른_작업에_묶인_커밋은_가져오지_않는다() throws Exception {
            String a = commit("캐시", "A.java");
            scan.scan(repoId);
            long id = itemOf("내 작업", a);
            service.setConfirmed(id, true);
            git("checkout", "-q", "main");
            commit("다른 일", "Z.java");
            git("cherry-pick", a);
            String copy = git("rev-parse", "HEAD").trim();
            scan.scan(repoId);
            long other = itemOf("다른 작업", copy);
            git("branch", "-q", "-D", "feat");
            scan.scan(repoId);
            assertThat(hashesOf(other)).containsExactly(copy);
            assertThat(hashesOf(id)).containsExactly(a);
        }

        @Test
        void 지운_브랜치를_되살리면_분석과_작업이_그대로_돌아온다() throws Exception {
            String a = commit("캐시", "A.java");
            scan.scan(repoId);
            long id = itemOf("캐시 도입", a);
            service.setConfirmed(id, true);
            git("checkout", "-q", "main");
            git("branch", "-q", "-D", "feat");
            scan.scan(repoId);
            assertThat(items.find(id).replacedCommits).isEqualTo(1);

            git("branch", "feat", a);
            assertThat(scan.scan(repoId).added()).isEqualTo(1);
            CommitLog c = commits.find(a);
            assertThat(c.summaryStatus).isEqualTo("DONE");   // LLM 을 다시 부르지 않는다
            assertThat(c.workItemId).isEqualTo(id);
            assertThat(items.find(id).replacedCommits).isZero();
        }
    }

    /** 커밋 목록을 그대로 한 묶음으로 답하는 가짜 LLM. '이미 있는 작업'이 있으면 그 작업에 넣는다 */
    WorkItemService withLlm(List<String> prompts, String work) {
        dev.logcraft.llm.LlmRouter llm = org.mockito.Mockito.mock(dev.logcraft.llm.LlmRouter.class);
        org.mockito.Mockito.when(llm.complete(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyBoolean())).thenAnswer(i -> {
            String user = i.getArgument(2);
            prompts.add((boolean) i.getArgument(3) + "|" + user);
            if (!user.contains("커밋 목록")) return new dev.logcraft.llm.LlmRouter.Result("{\"problem\":\"p\",\"solution\":\"s\"}", "m");
            List<String> hashes = java.util.regex.Pattern.compile("\\[([0-9a-f]{40})]").matcher(user).results().map(m -> "\"" + m.group(1) + "\"").toList();
            return new dev.logcraft.llm.LlmRouter.Result("{\"groups\":[{\"work\":\"" + work + "\",\"title\":\"새 작업\",\"hashes\":" + hashes + "}]}", "m");
        });
        return new WorkItemService(items, commits, notes, llm, JsonMapper.builder().build(), new DataSourceTransactionManager(ds),
                new EffectRecorder(session.getMapper(dev.logcraft.mapper.EffectMapper.class)));
    }

    void analyzed(String... hashes) {
        for (String h : hashes) new JdbcTemplate(ds).update("UPDATE commit_log SET summary_status = 'DONE', summary = '요약', resume_value = '중', analyzed_at = CURRENT_TIMESTAMP WHERE hash = ?", h);
        new JdbcTemplate(ds).update("UPDATE commit_log SET resume_value = '대상 아님', summary_status = 'DONE' WHERE message = 'init'");
    }

    @Test
    void 자동_묶기는_이어지는_커밋을_기존_초안에_넣는다() throws Exception {
        String a = commit("캐시 1", "A.java");
        scan.scan(repoId);
        analyzed(a);
        List<String> prompts = new java.util.ArrayList<>();
        long id = withLlm(prompts, "").suggestAutomatically(repoId, null, () -> false).get(0);
        assertThat(items.find(id).title).isEqualTo("새 작업");
        assertThat(items.find(id).problem).isEqualTo("p");
        assertThat(prompts).allMatch(p -> p.startsWith("true|"));   // 하루 한도에 센다
        assertThat(prompts.get(0)).doesNotContain("이미 있는 작업");

        String b = commit("캐시 2", "B.java");
        scan.scan(repoId);
        analyzed(b);
        prompts.clear();
        assertThat(withLlm(prompts, "W" + id).suggestAutomatically(repoId, null, () -> false)).containsExactly(id);
        assertThat(prompts.get(0)).contains("이미 있는 작업:\n[W" + id + "] 새 작업").contains("브랜치: feat");
        assertThat(hashesOf(id)).containsExactly(a, b);
        assertThat(items.count(repoId, null)).isEqualTo(1);
    }

    @Test
    void 자동_묶기는_확정하거나_고친_작업을_건드리지_않는다() throws Exception {
        String a = commit("캐시 1", "A.java");
        scan.scan(repoId);
        long mine = itemOf("내 작업", a);
        service.setConfirmed(mine, true);
        service.setConfirmed(mine, false);   // 초안으로 되돌려도 '손댄 것'이다
        String b = commit("캐시 2", "B.java");
        scan.scan(repoId);
        analyzed(b);
        List<String> prompts = new java.util.ArrayList<>();
        List<Long> made = withLlm(prompts, "W" + mine).suggestAutomatically(repoId, null, () -> false);   // LLM 이 우겨도
        assertThat(prompts.get(0)).doesNotContain("이미 있는 작업");
        assertThat(made).doesNotContain(mine);
        assertThat(hashesOf(mine)).containsExactly(a);
    }

    @Test
    void 한도에_걸려_요약하지_못한_초안은_다음에_이어_한다() throws Exception {
        String a = commit("캐시 1", "A.java");
        scan.scan(repoId);
        analyzed(a);
        List<String> prompts = new java.util.ArrayList<>();
        WorkItemService s = withLlm(prompts, "");
        long id = s.suggestAutomatically(repoId, null, () -> true).get(0);
        assertThat(prompts).hasSize(1);   // 묶기만 하고 멈춤
        assertThat(s.unsummarized()).containsExactly(id);
        s.summarize(id, true);
        assertThat(s.unsummarized()).isEmpty();
    }

    @Test
    void 마지막_커밋을_빼도_직접_남긴_내용이_있으면_지우지_않는다() throws Exception {
        String a = commit("a", "A.java"), b = commit("b", "B.java");
        scan.scan(repoId);
        long mine = itemOf("내 작업", a), draft = itemOf("초안", b);
        answer(mine, "답");
        assertThatThrownBy(() -> service.detachCommit(mine, a)).hasMessageContaining("작업 삭제");
        assertThat(hashesOf(mine)).containsExactly(a);
        service.detachCommit(draft, b);
        assertThat(items.find(draft)).isNull();
    }

    @Test
    void 같은_파일로_나가는_문서는_하나만_켜진다() {
        long old = insertDoc("ko"), now = insertDoc("ko"), en = insertDoc("en");
        assertThat(docs.find(now).exportable).isFalse();   // 새 문서는 꺼짐
        DocumentService d = new DocumentService(null, items, commits, notes, null, docs, null, null);
        assertThat(d.setExportable(old, true)).isZero();
        assertThat(d.setExportable(en, true)).isZero();
        assertThat(d.setExportable(now, true)).isEqualTo(1);
        assertThat(List.of(docs.find(old).exportable, docs.find(now).exportable, docs.find(en).exportable)).containsExactly(false, true, true);
        assertThat(d.setExportable(now, false)).isZero();
        assertThat(docs.find(old).exportable).isFalse();   // 뺐다고 예전 문서가 대신 나가지 않는다
    }

    long insertDoc(String lang) {
        Document d = new Document();
        d.type = "EVAL";
        d.title = "보고";
        d.contentMd = "x";
        d.lang = lang;
        docs.insert(d);
        return d.id;
    }
}
