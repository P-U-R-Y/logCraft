package dev.logcraft.service;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.LocalOffsetDateTimeTypeHandler;
import dev.logcraft.domain.Repo;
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
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** 실제 git 저장소와 실제 DB(H2 + 마이그레이션)로 스캔을 돌리는 시험의 준비물 */
abstract class ScanFixture {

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
}
