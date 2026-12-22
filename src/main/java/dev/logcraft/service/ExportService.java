package dev.logcraft.service;

import dev.logcraft.support.FailureLog;
import dev.logcraft.support.PathUtil;
import dev.logcraft.config.AppHome;
import dev.logcraft.config.RuntimeConfig;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.*;
import dev.logcraft.git.PathNormalizer;
import dev.logcraft.llm.CliProcess;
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
    static final List<String> MANAGED_DIRS = List.of("projects", "documents", "resume", "evaluation"); // resume, evaluation: 예전 구조 정리용

    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final RepoMapper repos;
    private final DocumentMapper docs;
    private final SettingsMapper settings;
    private final Sanitizer sanitizer;
    private final LlmRouter llm;
    private final ObjectMapper om;
    private final AppProperties.Export props;
    private final RuntimeConfig cfg;
    private final SecurityAudit audit;
    private final ReentrantLock lock = new ReentrantLock();
    private final DocumentTypes types;
    private final Path cacheFile = AppHome.home().resolve("export-cache.properties");
    /** 지난번에 내보낸 정제본 원문 (LLM 이 다시 쓰기 전). 미리보기에서 '원본에서 바뀐 줄'을 보여 주는 데만 쓴다. PC 에만 남는다 */
    private final Path lastSourceDir = AppHome.home().resolve("export-src");

    public ExportService(DocumentTypes types, WorkItemMapper items, NoteMapper notes, RepoMapper repos, DocumentMapper docs,
                         SettingsMapper settings, Sanitizer sanitizer, LlmRouter llm, ObjectMapper om, AppProperties app,
                         RuntimeConfig cfg, SecurityAudit audit) {
        this.cfg = cfg;
        this.audit = audit;
        this.types = types;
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

    /** 미리보기 한 파일: 지금 내보내면 내보내기 저장소에서 어떻게 되는지 */
    public record PreviewFile(String path, Status status, String content, List<String> diff) {
        public enum Status { NEW, CHANGED, SAME, DELETE, UNKNOWN }
    }

    /**
     * 내보내기는 파일을 덧붙이지 않고 '지금 상태'로 덮어쓴다. 그래서 미리보기에는 예전에 올린 내용도 그대로 보인다.
     * 실제로 무엇이 바뀌는지 알 수 있게, 내보내기 저장소에 있는 파일과 비교해 새로 생김/바뀜/그대로/지움을 붙인다.
     * export() 와 같은 규칙(finalContent, 캐시, staleFiles)으로 계산하므로 결과가 어긋나지 않는다.
     */
    public List<PreviewFile> previewChanges() throws IOException {
        Map<String, String> built = build();
        String exportPath = cfg.exportPath();
        Path root = exportPath == null || exportPath.isBlank() ? null : CliProcess.toPath(exportPath);
        boolean ready = root != null && Files.isDirectory(root.resolve(".git"));
        Properties cache = loadCache();
        List<PreviewFile> out = new ArrayList<>();
        for (Map.Entry<String, String> e : built.entrySet()) {
            String masked = sanitizer.sanitize(e.getValue());
            if (!ready) {
                out.add(new PreviewFile(e.getKey(), PreviewFile.Status.UNKNOWN, masked, List.of()));
                continue;
            }
            Path file = safeResolve(root, e.getKey());
            if (!Files.exists(file)) {
                out.add(new PreviewFile(e.getKey(), PreviewFile.Status.NEW, masked, List.of()));
                continue;
            }
            String old = Files.readString(file, StandardCharsets.UTF_8);
            if (cfg.exportLlmRewrite()) {
                // LLM 이 다시 쓴 결과는 미리 알 수 없다: 원본이 지난번과 같으면 export() 도 건너뛴다.
                // 바뀌었으면 지난번 원본과 비교해 '원본에서 바뀐 줄'을 보여 준다 (예전 버전이 만든 파일은 원본 기록이 없을 수 있다)
                boolean same = sha(masked).equals(cache.getProperty(e.getKey() + ".src"));
                List<String> diff = List.of();
                if (!same) {
                    String last = lastSource(e.getKey());
                    if (last != null) diff = changedLines(last, masked);
                }
                out.add(new PreviewFile(e.getKey(), same ? PreviewFile.Status.SAME : PreviewFile.Status.CHANGED, masked, diff));
            } else {
                String next = finalContent(masked);
                boolean same = next.equals(old);
                out.add(new PreviewFile(e.getKey(), same ? PreviewFile.Status.SAME : PreviewFile.Status.CHANGED, masked,
                        same ? List.of() : changedLines(old, next)));
            }
        }
        if (ready) {
            for (String stale : staleFiles(root, built.keySet())) {
                out.add(new PreviewFile(stale, PreviewFile.Status.DELETE, "", List.of()));
            }
        }
        return out;
    }

    private void saveLastSource(String key, String masked) {
        try {
            Path f = safeResolve(lastSourceDir, key);
            Files.createDirectories(PathUtil.parentOf(f));
            Files.writeString(f, masked, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            log.debug("export source save skipped: {}", e.toString()); // 미리보기 편의 기능이라 실패해도 내보내기는 계속
        }
    }

    private String lastSource(String key) {
        try {
            Path f = safeResolve(lastSourceDir, key);
            return Files.exists(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * 미리보기 화면용 요약: 파일 목록과 상태별 개수.
     * @param changes 실제로 커밋될 파일 수 (새 파일 + 바뀜 + 지움). 0 이면 내보내도 커밋하지 않는다
     * @param compared 내보내기 저장소와 비교했는지 (저장소를 정하지 않았으면 false)
     */
    public record ExportPreview(List<PreviewFile> files, Map<String, Long> counts, long changes, boolean compared) {}

    public ExportPreview previewSummary() throws IOException {
        List<PreviewFile> files = previewChanges();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (PreviewFile f : files) counts.merge(f.status().name(), 1L, Long::sum);
        long changes = counts.getOrDefault("NEW", 0L) + counts.getOrDefault("CHANGED", 0L) + counts.getOrDefault("DELETE", 0L);
        return new ExportPreview(files, counts, changes, !counts.containsKey("UNKNOWN"));
    }

    /** 규칙 정제를 마친 글이 실제 파일에 쓰이는 모양 (LLM 다시 쓰기를 끈 경우) */
    String finalContent(String masked) {
        return HEADER + sanitizer.sanitize(masked).strip() + "\n";
    }

    /** 내보내기 저장소 밖으로 나가는 경로는 쓰지 않는다 (이름 정리를 거친 값이지만 마지막으로 한 번 더) */
    static Path safeResolve(Path root, String key) {
        Path base = root.toAbsolutePath().normalize();
        Path p = base.resolve(key).normalize();
        if (!p.startsWith(base)) throw new IllegalStateException("내보내기 저장소 밖의 경로입니다: " + key);
        return p;
    }

    /**
     * 두 글의 줄 단위 차이: '- 지운 줄', '+ 더한 줄' 만. 너무 크면(줄 수 곱이 400만 넘음) 비교하지 않는다.
     */
    static List<String> changedLines(String oldText, String newText) {
        String[] a = oldText.split("\\R", -1), b = newText.split("\\R", -1);
        if ((long) a.length * b.length > 4_000_000L) return List.of("(파일이 커서 줄 단위 비교를 생략했습니다)");
        int[][] lcs = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--) {
            for (int j = b.length - 1; j >= 0; j--) {
                lcs[i][j] = a[i].equals(b[j]) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<String> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.length || j < b.length) {
            if (i < a.length && j < b.length && a[i].equals(b[j])) {
                i++;
                j++;
            } else if (i < a.length && (j == b.length || lcs[i + 1][j] >= lcs[i][j + 1])) {
                if (!a[i].isBlank()) out.add("- " + a[i]); // 지운 줄을 먼저
                i++;
            } else {
                if (!b[j].isBlank()) out.add("+ " + b[j]);
                j++;
            }
        }
        return out;
    }

    public ExportLog export() {
        if (!lock.tryLock()) {
            ExportLog busy = new ExportLog();
            busy.status = Status.Export.FAILED;
            busy.message = "이미 내보내는 중입니다";
            return busy;
        }
        ExportLog result = new ExportLog();
        List<String> changed = new ArrayList<>();
        try {
            if (!cfg.exportConfigured()) {
                throw new IllegalStateException("내보내기 저장소를 먼저 정하세요 (설정 화면 맨 아래 '고급 설정' → 내보내기 저장소 위치)");
            }
            Path root = Path.of(cfg.exportPath()).toAbsolutePath();
            checkTarget(root);
            // 다른 PC·GitHub 화면에서 올린 커밋이 있으면 먼저 받아 둔다 (push 가 거절되지 않게)
            boolean tracking = cfg.exportPush() && hasUpstream(root);
            if (tracking) syncFromRemote(root);
            Properties cache = loadCache();
            Map<String, String> built = build();
            for (Map.Entry<String, String> e : built.entrySet()) {
                String masked = sanitizer.sanitize(e.getValue());
                String key = e.getKey();
                String hash = sha(masked);
                Path file = safeResolve(root, key);
                String content;
                if (hash.equals(cache.getProperty(key + ".src")) && Files.exists(file)) {
                    continue; // 원본이 그대로면 다시 만들지 않는다 (LLM 호출 절약)
                }
                content = finalContent(cfg.exportLlmRewrite() ? rewrite(masked) : masked);
                saveLastSource(key, masked);
                Files.createDirectories(PathUtil.parentOf(file));
                String old = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
                if (!content.equals(old)) {
                    Files.writeString(file, content, StandardCharsets.UTF_8);
                    changed.add(key);
                }
                cache.setProperty(key + ".src", hash);
            }
            // 내보내기를 끄거나 지운 작업·문서의 파일은 저장소에서도 지운다 (공개된 채 남지 않게)
            for (String stale : staleFiles(root, built.keySet())) {
                Path f = root.resolve(stale);
                Files.delete(f);
                cache.remove(stale + ".src");
                try {
                    Files.deleteIfExists(safeResolve(lastSourceDir, stale));
                } catch (IOException | RuntimeException ignore) {
                    // 원본 기록은 미리보기용이라 남아도 문제없다
                }
                changed.add(stale + " (삭제)");
                // 비어 버린 폴더도 지운다 (관리 폴더 안에서만)
                for (Path dir = f.getParent(); dir != null && !dir.equals(root); dir = dir.getParent()) {
                    try (var in = Files.list(dir)) {
                        if (in.findAny().isPresent()) break;
                    }
                    Files.delete(dir);
                }
            }
            saveCache(cache);

            // 없는 폴더를 pathspec 으로 주면 git 이 실패하므로, 있거나 git 이 아는 폴더만 넘긴다
            List<String> dirs = presentDirs(root);
            String status = "";
            if (!dirs.isEmpty()) {
                List<String> add = new ArrayList<>(List.of("add", "-A", "--"));
                add.addAll(dirs);
                git(root, add.toArray(String[]::new));
                List<String> st = new ArrayList<>(List.of("status", "--porcelain", "--"));
                st.addAll(dirs);
                status = git(root, st.toArray(String[]::new)).trim();
            }
            if (status.isEmpty()) {
                if (tracking && ahead(root) > 0) {
                    // 지난번에 커밋만 되고 push 가 실패한 것이 남아 있으면 이번에 올린다
                    push(root);
                    result.status = Status.Export.PUSHED;
                    result.message = "바뀐 내용은 없고, 지난번에 올리지 못한 커밋을 push 했습니다";
                } else {
                    result.status = Status.Export.NO_CHANGE;
                    result.message = "바뀐 내용이 없습니다";
                }
            } else {
                // 관리 폴더만 커밋한다 (사용자가 따로 올려 둔 변경은 섞지 않는다)
                List<String> commit = new ArrayList<>(List.of("commit", "-m", "docs: update work log " + LocalDate.now(), "--"));
                commit.addAll(changedTopDirs(status));
                git(root, commit.toArray(String[]::new));
                result.gitCommitHash = git(root, "rev-parse", "HEAD").trim();
                if (cfg.exportPush()) {
                    push(root);
                    result.status = Status.Export.PUSHED;
                    result.message = "커밋하고 push 했습니다 (" + changed.size() + "개 파일)";
                } else {
                    result.status = Status.Export.COMMITTED;
                    result.message = "커밋했습니다 (push 꺼짐)";
                }
            }
        } catch (IOException | InterruptedException | RuntimeException e) {   // git·파일 오류, 끄는 중, 정제 실패 모두 실패 기록으로
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            FailureLog.warn(log, "내보내기 실패", e);
            if (e instanceof Sanitizer.MaskRuleException m && audit != null) {
                audit.record(SecurityAudit.Kind.EXPORT_STOPPED, "정제 규칙 #" + m.ruleId + " 적용 실패");
            }
            result.status = Status.Export.FAILED;
            // 우리가 정한 안내(정제 규칙 실패, 내보내기 위치 없음)는 그대로, git 오류만 풀어서 설명한다
            result.message = e instanceof IllegalStateException ? e.getMessage() : explainGitError(e.getMessage(), cfg.exportPath());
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
                // 기간은 커밋의 처음·마지막 시각이라 함께 채워지지만, 한쪽만 비어도 내보내기 전체가 멈추지 않게 비워 둔다
                if (w.startedAt != null) sb.append("- 기간: ").append(ym(w.startedAt.toLocalDate())).append(" ~ ")
                        .append(w.endedAt == null ? "" : ym(w.endedAt.toLocalDate())).append('\n');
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
        // 문서: '내보내기 포함'으로 표시한 것만, 종류·기간·언어마다 하나 (최신순으로 오므로 처음 본 것을 쓴다).
        // 한국어는 예전 이름 그대로, 다른 언어는 .en.md 처럼 언어를 붙여 번역본이 원본을 덮어쓰지 않게 한다
        Map<String, String> folders = new HashMap<>();
        for (DocumentTypes.Kind k : types.list()) folders.put(k.code(), k.folder());
        for (Document d : docs.findAll()) {
            if (!d.exportable) continue;
            String folder = folders.getOrDefault(d.type, d.type.toLowerCase());
            String name = (d.periodFrom == null ? "all" : d.periodFrom + "_" + d.periodTo)
                    + ("ko".equals(Document.normalizeLang(d.lang)) ? "" : "." + Document.normalizeLang(d.lang));
            files.putIfAbsent("documents/" + folder + "/" + name + ".md", d.contentMd);
        }
        return files;
    }

    /** 관리 폴더 중 파일이 있거나, git 이 이미 기록하고 있는 것 (빈 폴더를 pathspec 으로 주면 git 이 실패한다) */
    private List<String> presentDirs(Path root) throws IOException, InterruptedException {
        List<String> out = new ArrayList<>();
        for (String d : MANAGED_DIRS) {
            Path dir = root.resolve(d);
            boolean hasFiles = false;
            if (Files.isDirectory(dir)) {
                try (var w = Files.walk(dir)) {
                    hasFiles = w.anyMatch(Files::isRegularFile);
                }
            }
            if (hasFiles || !git(root, "ls-files", "--", d).isBlank() || inHead(root, d)) out.add(d);
        }
        return out;
    }

    private boolean inHead(Path root, String dir) {
        try {
            return !git(root, "ls-tree", "--name-only", "HEAD", "--", dir).isBlank();
        } catch (Exception e) {
            return false; // 아직 커밋이 하나도 없는 저장소
        }
    }

    /** git status --porcelain 결과에서 바뀐 파일들의 최상위 폴더 */
    static List<String> changedTopDirs(String porcelain) {
        Set<String> out = new LinkedHashSet<>();
        for (String line : porcelain.split("\\R")) {
            if (line.length() < 4) continue;
            for (String path : line.substring(3).split(" -> ")) {
                String p = path.trim().replace("\"", "");
                int slash = p.indexOf('/');
                if (slash > 0) out.add(p.substring(0, slash));
            }
        }
        return new ArrayList<>(out);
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

    private String rewrite(String masked) {
        LlmRouter.Result r = llm.complete(LlmTask.SANITIZE, Prompts.SANITIZE.text(), "# 원문\n" + masked);
        return r.text().isBlank() ? masked : r.text();
    }

    private void checkTarget(Path root) {
        if (!Files.isDirectory(root.resolve(".git"))) {
            throw new IllegalStateException("내보내기 폴더가 git 저장소가 아닙니다: " + root + " (git clone 한 폴더를 적어 주세요. 설정 → 고급 설정 → 내보내기 저장소 위치)");
        }
        String norm = PathNormalizer.normalize(root.toString());
        for (Repo r : repos.findAll()) {
            if (norm.equals(PathNormalizer.normalize(r.localPath))) {
                throw new IllegalStateException("내보내기 폴더가 분석 대상 저장소로 등록돼 있습니다. 저장소 목록에서 지우세요.");
            }
        }
    }

    private boolean hasUpstream(Path root) {
        try {
            git(root, "rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{u}");
            return true;
        } catch (Exception e) {
            return false; // 원격 브랜치를 따라가지 않는 저장소: 받아올 것도 없다
        }
    }

    private int ahead(Path root) throws IOException, InterruptedException {
        return Integer.parseInt(git(root, "rev-list", "--count", "@{u}..HEAD").trim());
    }

    /** 원격의 새 커밋을 받아 내 커밋을 그 위로 옮긴다. 충돌하면 원래대로 되돌리고 알려 준다 */
    private void syncFromRemote(Path root) throws IOException, InterruptedException {
        try {
            git(root, "pull", "--rebase", "--autostash");
        } catch (IOException e) {
            try {
                git(root, "rebase", "--abort");
            } catch (Exception ignore) {
                // rebase 중이 아니었으면 되돌릴 것도 없다
            }
            throw new IOException("원격 저장소의 변경을 받아오지 못했습니다: " + e.getMessage(), e);
        }
    }

    /** push 가 '원격이 앞서 있음'으로 거절되면 한 번 받아온 뒤 다시 올린다 (그사이 다른 곳에서 push 한 경우) */
    private void push(Path root) throws IOException, InterruptedException {
        try {
            git(root, "push");
        } catch (IOException e) {
            if (!isBehind(e.getMessage())) throw e;
            syncFromRemote(root);
            git(root, "push");
        }
    }

    static boolean isBehind(String gitOutput) {
        String m = gitOutput == null ? "" : gitOutput;
        return m.contains("fetch first") || m.contains("non-fast-forward") || m.contains("Updates were rejected because the tip");
    }

    /** git 의 영어 오류를 무엇을 하면 되는지 알 수 있는 문장으로 */
    static String explainGitError(String msg, String exportPath) {
        if (msg == null) return "내보내기에 실패했습니다";
        String where = exportPath == null ? "내보내기 폴더" : exportPath;
        if (msg.contains("CONFLICT") || msg.contains("could not apply") || msg.contains("Merge conflict")) {
            return "원격 저장소와 같은 파일이 서로 다르게 바뀌어 자동으로 합치지 못했습니다. 아무것도 바꾸지 않고 되돌렸습니다. "
                    + where + " 에서 git pull 로 직접 맞춘 뒤 다시 내보내세요. (원문: " + clip(msg) + ")";
        }
        if (isBehind(msg)) {
            return "원격 저장소에 이 PC에 없는 커밋이 있어 push 가 거절됐습니다. " + where
                    + " 에서 git pull --rebase 후 다시 내보내세요. (원문: " + clip(msg) + ")";
        }
        if (msg.contains("has no upstream branch") || msg.contains("No configured push destination")) {
            return "내보내기 저장소의 브랜치가 원격 저장소를 따라가지 않아 어디로 올릴지 모릅니다. PowerShell 에서 " + where
                    + " 로 가서 git push -u origin main 을 한 번 실행한 뒤 다시 내보내세요 (원격이 없으면 git remote add origin <주소> 먼저). (원문: "
                    + clip(msg) + ")";
        }
        if (msg.contains("Host key verification failed")) {
            return "처음 접속하는 서버라 SSH 가 호스트 키 확인을 기다립니다. PowerShell 에서 " + where
                    + " 로 가서 git fetch 를 한 번 실행해 'yes' 로 등록한 뒤 다시 내보내세요. (원문: " + clip(msg) + ")";
        }
        if (msg.contains("could not read Username") || msg.contains("terminal prompts disabled") || msg.contains("Authentication failed")) {
            return "원격 저장소가 로그인을 요구합니다. logCraft 는 로그인 창을 띄우지 않으므로, PowerShell 에서 " + where
                    + " 로 가서 git push 를 한 번 해 로그인 정보를 저장하거나 SSH 주소(git@github.com:…)를 쓰세요. (원문: " + clip(msg) + ")";
        }
        if (msg.contains("Permission denied") || msg.contains("denied to") || msg.contains("publickey") || msg.contains("write access") || msg.contains("403")) {
            return "GitHub 이 push 권한을 거절했습니다. 배포 키(deploy key)라면 'Allow write access' 로 등록했는지, SSH 키가 맞는지 확인하세요. (원문: "
                    + clip(msg) + ")";
        }
        if (msg.contains("Could not resolve host") || msg.contains("Connection timed out") || msg.contains("unable to access")) {
            return "GitHub 에 연결하지 못했습니다. 네트워크(회사 방화벽·VPN)를 확인하세요. 커밋은 PC에 남아 있어 다음 내보내기 때 함께 올라갑니다. (원문: "
                    + clip(msg) + ")";
        }
        return msg;
    }

    private static String clip(String s) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    /**
     * git 을 사람의 입력 없이 실행한다. 이 실행에서는 git 이 묻지 못하게 막는다:
     * <ul>
     *   <li>GIT_TERMINAL_PROMPT=0, GCM_INTERACTIVE=never — 사용자 이름·비밀번호를 묻는 대신 바로 실패</li>
     *   <li>ssh 는 BatchMode=yes — 처음 보는 호스트 키나 키 암호를 묻는 대신 바로 실패.
     *       저장소에 core.sshCommand(배포 키 설정 등)가 있으면 그 명령 뒤에 옵션만 붙이고, 덮어쓰지 않는다</li>
     *   <li>LC_ALL=C — 오류 문장을 영어로 받아 거절·권한·네트워크를 정확히 구분</li>
     * </ul>
     * 출력은 따로 읽고, 시간 안에 끝나지 않으면 git 과 그 자식(ssh, 자격 증명 도우미)까지 끈다.
     * 예전에는 출력을 다 읽은 뒤에 시간을 재서, git 이 무언가를 묻고 기다리면 영원히 멈췄다.
     */
    String git(Path dir, String... args) throws IOException {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        boolean network = NETWORK_COMMANDS.contains(args[0]);
        if (network && System.getenv("GIT_SSH_COMMAND") == null) {
            String ssh = batchSshCommand(dir);
            if (ssh != null) cmd.addAll(List.of("-c", "core.sshCommand=" + ssh));
        }
        cmd.addAll(Arrays.asList(args));
        long timeout = network ? networkTimeoutSeconds : localTimeoutSeconds;
        CliProcess.Result r;
        try {
            r = CliProcess.run(cmd, null, null, timeout, StandardCharsets.UTF_8, GIT_ENV);
        } catch (CliProcess.TimedOut e) {
            throw new IOException("git " + args[0] + " 이(가) " + timeout + "초 안에 끝나지 않아 멈췄습니다. "
                    + (network ? "네트워크나 인증(SSH 키·로그인)이 응답하지 않았을 수 있습니다" : "저장소가 다른 작업에 잠겨 있을 수 있습니다"), e);
        } catch (CliProcess.StartFailed e) {
            throw new IOException("git 을 실행하지 못했습니다. Git 이 설치돼 있고 PATH 에 있는지 확인하세요", e);
        }
        if (!r.ok()) {
            String detail = (r.stderr() + "\n" + r.stdout()).trim();
            throw new IOException("git " + String.join(" ", args) + " 실패: " + detail);
        }
        return r.stdout();
    }

    /**
     * 이번 실행에 쓸 ssh 명령: 저장소(또는 전역)의 core.sshCommand 가 있으면 그 뒤에 BatchMode 를 붙이고,
     * 없으면 기본 ssh 에 붙인다. ssh 가 아닌 명령(plink 등)이면 건드리지 않는다(null).
     */
    String batchSshCommand(Path dir) {
        String configured = "";
        try {
            configured = git(dir, "config", "--get", "core.sshCommand").trim();
        } catch (IOException e) {
            // 설정이 없으면 git config 가 1 로 끝난다: 기본 ssh 를 쓴다
        }
        return withBatchMode(configured);
    }

    static String withBatchMode(String configured) {
        if (configured == null || configured.isBlank()) return "ssh -o BatchMode=yes";
        if (configured.contains("BatchMode")) return configured;
        String c = configured.trim();
        // 첫 낱말이 실행 파일: "C:/Program Files/.../ssh.exe" 처럼 따옴표로 감싼 경로는 따옴표까지
        String first = c.startsWith("\"") && c.indexOf('"', 1) > 0 ? c.substring(1, c.indexOf('"', 1)) : c.split("\\s+")[0];
        first = first.toLowerCase(Locale.ROOT);
        boolean isSsh = first.endsWith("ssh") || first.endsWith("ssh.exe");
        return isSsh ? configured.trim() + " -o BatchMode=yes" : null;
    }

    /** 원격과 주고받는 명령 (느릴 수 있어 시간을 넉넉히) */
    static final Set<String> NETWORK_COMMANDS = Set.of("push", "pull", "fetch");

    /** git 이 사람에게 묻지 않고 바로 실패하게 하는 환경 */
    static final Map<String, String> GIT_ENV = Map.of(
            "GIT_TERMINAL_PROMPT", "0",
            "GCM_INTERACTIVE", "never",
            "SSH_ASKPASS_REQUIRE", "never",
            "LC_ALL", "C");

    private volatile long networkTimeoutSeconds = 120;
    private volatile long localTimeoutSeconds = 30;

    /** 테스트용: 멈춤을 빨리 확인하려고 시간을 줄인다 */
    void timeouts(long network, long local) {
        this.networkTimeoutSeconds = network;
        this.localTimeoutSeconds = local;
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
            Files.createDirectories(PathUtil.parentOf(cacheFile));
            try (OutputStream os = Files.newOutputStream(cacheFile)) {
                p.store(os, "logCraft export cache");
            }
        } catch (IOException ignore) {
        }
    }

    private String tech(String json) {
        try {
            List<String> l = new ArrayList<>();
            om.readTree(json == null ? "[]" : json).forEach(n -> l.add(n.asString("")));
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
