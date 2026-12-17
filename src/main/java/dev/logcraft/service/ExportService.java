package dev.logcraft.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.*;
import dev.logcraft.git.PathNormalizer;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 확정했고 '내보내기 가능'으로 표시한 작업과 생성 문서를 정제해서 내보내기 저장소에 쓰고,
 * 커밋한 뒤 push 한다. 원본(DB)은 PC 밖으로 나가지 않는다.
 */
@Service
public class ExportService {

    private static final Logger log = LoggerFactory.getLogger(ExportService.class);
    private static final String MARKER = "<!-- logCraft가 만든 파일입니다.";
    /** 예전 이름으로 만든 파일도 이 프로그램이 관리하는 파일로 본다 */
    private static final String LEGACY_MARKER = "<!-- career-log-assistant가 만든 파일입니다.";
    private static final String HEADER = MARKER + " 직접 고치면 다음 내보내기에서 덮어씁니다. -->\n\n";
    /** 이 프로그램이 관리하는 폴더. 이 밖의 파일은 건드리지 않고, git add 도 이 폴더만 한다 */
    static final List<String> MANAGED_DIRS = List.of("projects", "resume", "evaluation");

    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final RepoMapper repos;
    private final DocumentMapper docs;
    private final SettingsMapper settings;
    private final Sanitizer sanitizer;
    private final LlmRouter llm;
    private final ObjectMapper om;
    private final AppProperties.Export props;
    private final dev.logcraft.config.RuntimeConfig cfg;
    private final ReentrantLock lock = new ReentrantLock();
    private final Path cacheFile = dev.logcraft.config.AppHome.home().resolve("export-cache.properties");

    public ExportService(WorkItemMapper items, NoteMapper notes, RepoMapper repos, DocumentMapper docs,
                         SettingsMapper settings, Sanitizer sanitizer, LlmRouter llm, ObjectMapper om, AppProperties app,
                         dev.logcraft.config.RuntimeConfig cfg) {
        this.cfg = cfg;
        this.items = items;
        this.notes = notes;
        this.repos = repos;
        this.docs = docs;
        this.settings = settings;
        this.sanitizer = sanitizer;
        this.llm = llm;
        this.om = om;
        this.props = app.export();
    }

    /** 내보낼 파일 미리보기 (정제 후 내용). LLM 재작성은 하지 않는다. */
    public Map<String, String> preview() {
        Map<String, String> out = new LinkedHashMap<>();
        build().forEach((k, v) -> out.put(k, sanitizer.sanitize(v)));
        return out;
    }

    public ExportLog export() {
        if (!lock.tryLock()) {
            ExportLog busy = new ExportLog();
            busy.status = "FAILED";
            busy.message = "이미 내보내는 중입니다";
            return busy;
        }
        ExportLog result = new ExportLog();
        List<String> changed = new ArrayList<>();
        try {
            if (!cfg.exportConfigured()) {
                throw new IllegalStateException("내보내기 저장소를 먼저 정하세요 (설정 → 동작 설정 → 내보내기 저장소 위치)");
            }
            Path root = Path.of(cfg.exportPath()).toAbsolutePath();
            checkTarget(root);
            Properties cache = loadCache();
            Map<String, String> built = build();
            for (Map.Entry<String, String> e : built.entrySet()) {
                String masked = sanitizer.sanitize(e.getValue());
                String key = e.getKey();
                String hash = sha(masked);
                Path file = root.resolve(key);
                String content;
                if (hash.equals(cache.getProperty(key + ".src")) && Files.exists(file)) {
                    continue; // 원본이 그대로면 다시 만들지 않는다 (LLM 호출 절약)
                }
                content = cfg.exportLlmRewrite() ? rewrite(masked) : masked;
                content = HEADER + sanitizer.sanitize(content).strip() + "\n";
                Files.createDirectories(file.getParent());
                String old = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
                if (!content.equals(old)) {
                    Files.writeString(file, content, StandardCharsets.UTF_8);
                    changed.add(key);
                }
                cache.setProperty(key + ".src", hash);
            }
            // 내보내기를 끄거나 지운 작업·문서의 파일은 저장소에서도 지운다 (공개된 채 남지 않게)
            for (String stale : staleFiles(root, built.keySet())) {
                Files.delete(root.resolve(stale));
                cache.remove(stale + ".src");
                changed.add(stale + " (삭제)");
            }
            saveCache(cache);

            List<String> add = new ArrayList<>(List.of("add", "-A", "--"));
            add.addAll(MANAGED_DIRS);
            git(root, add.toArray(String[]::new));
            List<String> st = new ArrayList<>(List.of("status", "--porcelain", "--"));
            st.addAll(MANAGED_DIRS);
            String status = git(root, st.toArray(String[]::new)).trim();
            if (status.isEmpty()) {
                result.status = "NO_CHANGE";
                result.message = "바뀐 내용이 없습니다";
            } else {
                // 관리 폴더만 커밋한다 (사용자가 따로 올려 둔 변경은 섞지 않는다)
                List<String> commit = new ArrayList<>(List.of("commit", "-m", "docs: update work log " + LocalDate.now(), "--"));
                commit.addAll(MANAGED_DIRS);
                git(root, commit.toArray(String[]::new));
                result.gitCommitHash = git(root, "rev-parse", "HEAD").trim();
                if (cfg.exportPush()) {
                    git(root, "push");
                    result.status = "PUSHED";
                    result.message = "커밋하고 push 했습니다 (" + changed.size() + "개 파일)";
                } else {
                    result.status = "COMMITTED";
                    result.message = "커밋했습니다 (push 꺼짐)";
                }
            }
        } catch (Exception e) {
            log.warn("export failed: {}", e.getMessage());
            result.status = "FAILED";
            result.message = e.getMessage();
        } finally {
            ArrayNode files = om.createArrayNode();
            changed.forEach(files::add);
            result.files = files.toString();
            settings.addExportLog(result);
            lock.unlock();
        }
        return result;
    }

    /** 파일 경로 → 정제 전 Markdown */
    Map<String, String> build() {
        Map<String, String> files = new LinkedHashMap<>();
        Map<String, List<WorkItem>> byProject = new TreeMap<>();
        for (WorkItem w : items.findExportable()) byProject.computeIfAbsent(w.exportName, k -> new ArrayList<>()).add(w);
        Map<Long, Repo> repoCache = new HashMap<>();
        for (Map.Entry<String, List<WorkItem>> e : byProject.entrySet()) {
            StringBuilder sb = new StringBuilder("# ").append(e.getKey()).append("\n\n");
            Repo r = repoCache.computeIfAbsent(e.getValue().get(0).repositoryId, repos::find);
            if (r.myRole != null && !r.myRole.isBlank()) sb.append("역할: ").append(r.myRole).append("\n\n");
            for (WorkItem w : e.getValue()) {
                sb.append("## ").append(w.title).append("\n\n");
                if (w.startedAt != null) sb.append("- 기간: ").append(ym(w.startedAt.toLocalDate())).append(" ~ ").append(ym(w.endedAt.toLocalDate())).append('\n');
                if (w.problem != null) sb.append("- 문제: ").append(w.problem).append('\n');
                if (w.solution != null) sb.append("- 해결: ").append(w.solution).append('\n');
                if (w.result != null) sb.append("- 결과: ").append(w.result).append('\n');
                sb.append("- 기술: ").append(tech(w.techStack)).append('\n');
                for (WorkItemNote n : notes.findByWorkItem(w.id)) {
                    if (n.isAnswered()) sb.append("- 보강: ").append(n.question).append(" → ").append(n.answer).append('\n');
                }
                sb.append('\n');
            }
            files.put("projects/" + e.getKey() + ".md", sb.toString());
        }
        latest(DocType.RESUME).ifPresent(d -> files.put("resume/bullets.md", d.contentMd));
        latest(DocType.CAREER).ifPresent(d -> files.put("resume/career.md", d.contentMd));
        latest(DocType.PORTFOLIO).ifPresent(d -> files.put("resume/portfolio.md", d.contentMd));
        // 같은 기간의 인사평가 문서가 여러 개면 가장 최근 것만 (최신순으로 오므로 처음 본 것을 쓴다)
        for (Document d : docs.findByType(DocType.EVAL)) {
            String name = d.periodFrom == null ? "all" : d.periodFrom + "_" + d.periodTo;
            files.putIfAbsent("evaluation/" + name + ".md", d.contentMd);
        }
        return files;
    }

    /** 관리 폴더 안에서 이 프로그램이 만든 파일(표시 줄로 확인) 중 이번에 만들지 않은 것 */
    static List<String> staleFiles(Path root, Set<String> keep) throws IOException {
        List<String> out = new ArrayList<>();
        for (String dir : MANAGED_DIRS) {
            Path d = root.resolve(dir);
            if (!Files.isDirectory(d)) continue;
            try (var files = Files.walk(d)) {
                for (Path f : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".md")).toList()) {
                    String key = root.relativize(f).toString().replace('\\', '/');
                    if (keep.contains(key)) continue;
                    String head;
                    try (var r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                        head = r.readLine();
                    }
                    if (head != null && (head.startsWith(MARKER) || head.startsWith(LEGACY_MARKER))) out.add(key);
                }
            }
        }
        return out;
    }

    private Optional<Document> latest(String type) {
        return docs.findAll().stream().filter(d -> type.equals(d.type)).findFirst();
    }

    private String rewrite(String masked) {
        LlmRouter.Result r = llm.complete(LlmTask.SANITIZE, Prompts.SANITIZE.text(), "# 원문\n" + masked);
        return r.text().isBlank() ? masked : r.text();
    }

    private void checkTarget(Path root) {
        if (!Files.isDirectory(root.resolve(".git"))) {
            throw new IllegalStateException("내보내기 폴더가 git 저장소가 아닙니다: " + root + " (app.export.local-path 확인)");
        }
        String norm = PathNormalizer.normalize(root.toString());
        for (Repo r : repos.findAll()) {
            if (norm.equals(PathNormalizer.normalize(r.localPath))) {
                throw new IllegalStateException("내보내기 폴더가 분석 대상 저장소로 등록돼 있습니다. 저장소 목록에서 지우세요.");
            }
        }
    }

    private String git(Path dir, String... args) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(dir.toString());
        cmd.addAll(Arrays.asList(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out;
        try (InputStream in = p.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IOException("git " + args[0] + " 시간 초과");
        }
        if (p.exitValue() != 0) throw new IOException("git " + String.join(" ", args) + " 실패: " + out.trim());
        return out;
    }

    private Properties loadCache() {
        Properties p = new Properties();
        if (Files.exists(cacheFile)) {
            try (InputStream in = Files.newInputStream(cacheFile)) {
                p.load(in);
            } catch (IOException ignore) {
            }
        }
        return p;
    }

    private void saveCache(Properties p) {
        try {
            Files.createDirectories(cacheFile.getParent());
            try (OutputStream os = Files.newOutputStream(cacheFile)) {
                p.store(os, "logCraft export cache");
            }
        } catch (IOException ignore) {
        }
    }

    private String tech(String json) {
        try {
            List<String> l = new ArrayList<>();
            om.readTree(json == null ? "[]" : json).forEach(n -> l.add(n.asText()));
            return l.isEmpty() ? "-" : String.join(", ", l);
        } catch (Exception e) {
            return "-";
        }
    }

    private static String ym(LocalDate d) {
        return d.getYear() + "." + String.format("%02d", d.getMonthValue());
    }

    private static String sha(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
