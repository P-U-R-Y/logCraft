package dev.logcraft.demo;

import dev.logcraft.support.PathUtil;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import dev.logcraft.config.AppHome;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.DocType;
import dev.logcraft.domain.Repo;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.mapper.NoteMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import dev.logcraft.mapper.WorkItemMapper;
import dev.logcraft.service.*;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * 데모 모드(--demo)에서 처음 켤 때 가상 저장소와 기록을 만든다.
 * LLM 대신 DemoEngine 을 쓰고, 나머지는 실제 서비스 코드를 그대로 호출한다.
 */
@Component
@ConditionalOnProperty(name = "app.demo", havingValue = "true")
public class DemoSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);

    private final ObjectMapper om;
    private final RepoMapper repos;
    private final SettingsMapper settings;
    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final RuntimeConfig cfg;
    private final RepoService repoService;
    private final ScanService scan;
    private final AnalysisService analysis;
    private final WorkItemService workItems;
    private final DocumentTypes types;
    private final DocumentService documents;
    private final AssistantService assistant;

    public DemoSeeder(ObjectMapper om, RepoMapper repos, SettingsMapper settings, WorkItemMapper items, NoteMapper notes,
                      RuntimeConfig cfg, RepoService repoService, ScanService scan, AnalysisService analysis,
                      WorkItemService workItems, DocumentTypes types, DocumentService documents, AssistantService assistant) {
        this.om = om;
        this.repos = repos;
        this.settings = settings;
        this.items = items;
        this.notes = notes;
        this.cfg = cfg;
        this.repoService = repoService;
        this.scan = scan;
        this.analysis = analysis;
        this.workItems = workItems;
        this.types = types;
        this.documents = documents;
        this.assistant = assistant;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (!repos.findAll().isEmpty()) return; // 이미 만든 데모
        seed(AppHome.home().resolve("sample"));
    }

    /** 테스트에서도 같은 흐름을 쓴다 */
    public void seed(Path sampleRoot) throws Exception {
        DemoScenario s = DemoScenario.load(om);
        JsonNode root = s.root();
        Path repoDir = createRepository(s, sampleRoot.resolve(root.path("repo").path("name").asString("")));

        settings.addAuthorEmail(root.path("author").path("email").asString(""));
        cfg.save(Map.of(RuntimeConfig.Keys.COMMIT_ENGINE, "demo", RuntimeConfig.Keys.WRITER_ENGINE, "demo", RuntimeConfig.Keys.BATCH_SIZE, "50"));

        Repo r = new Repo();
        r.localPath = repoDir.toString();
        r.projectName = root.path("repo").path("projectName").asString("");
        r.myRole = root.path("repo").path("myRole").asString("");
        repoService.register(r);

        scan.scan(r.id);
        while (analysis.processPending(false) > 0) {
            // 대기 커밋이 없어질 때까지
        }
        workItems.suggest(r.id, true);
        applyAnswersAndStatus(s);

        LocalDate today = LocalDate.now();
        documents.generate(DocType.REPORT, "", today.minusDays(90), today, false, false);
        documents.generate(DocType.PORTFOLIO, "성능 개선", null, null, true, false);
        JsonNode t = root.path("template");
        long templateId = types.save(t.path("name").asString(""), t.path("instruction").asString(""), t.path("external").asBoolean()).id;
        documents.generate("T" + templateId, "", today.minusDays(30), today, false, false);
        assistant.ask(root.path("assistantQuestion").asString(""), null, null);
        log.info("데모 데이터를 만들었습니다: 커밋 {}개, 작업 {}개", root.path("commits").size(), items.count(null, null));
    }

    /** 시나리오의 커밋을 날짜대로 쌓은 git 저장소 */
    private Path createRepository(DemoScenario s, Path dir) throws Exception {
        Files.createDirectories(dir);
        JsonNode author = s.root().path("author");
        ZonedDateTime base = LocalDate.now().atTime(10, 30).atZone(ZoneId.systemDefault());
        int i = 0;
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("main").call()) {
            for (JsonNode c : s.commits()) {
                Iterator<Map.Entry<String, JsonNode>> files = c.path("files").properties().iterator();
                while (files.hasNext()) {
                    Map.Entry<String, JsonNode> f = files.next();
                    Path p = dir.resolve(f.getKey());
                    Files.createDirectories(PathUtil.parentOf(p));
                    Files.writeString(p, f.getValue().asString(""), StandardCharsets.UTF_8);
                }
                git.add().addFilepattern(".").call();
                ZonedDateTime when = base.minusDays(c.path("daysAgo").asLong()).plusMinutes(37L * i++);
                PersonIdent who = new PersonIdent(author.path("name").asString(""), author.path("email").asString(""),
                        when.toInstant(), when.getZone());
                git.commit().setMessage(c.path("message").asString("")).setAuthor(who).setCommitter(who).setSign(false).call();
            }
        }
        return dir;
    }

    /** 몇몇 보강 질문에 답하고, 시나리오대로 작업을 확정한다 */
    private void applyAnswersAndStatus(DemoScenario s) {
        for (WorkItem w : items.listPage(null, null, null, 100, 0)) {
            Optional<JsonNode> work = s.workByTitle(w.title);
            if (work.isEmpty()) continue;
            JsonNode answers = work.get().path("answers");
            for (WorkItemNote n : notes.findByWorkItem(w.id)) {
                if (answers.has(n.question)) workItems.answer(n.id, answers.path(n.question).asString(""));
            }
            if (work.get().path("confirm").asBoolean()) workItems.setConfirmed(w.id, true);
        }
    }
}
