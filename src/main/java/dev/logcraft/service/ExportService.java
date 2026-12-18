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
    private final dev.logcraft.config.RuntimeConfig cfg;
    private final ReentrantLock lock = new ReentrantLock();
    private final DocumentTypes types;
    private final Path cacheFile = dev.logcraft.config.AppHome.home().resolve("export-cache.properties");

    public ExportService(DocumentTypes types, WorkItemMapper items, NoteMapper notes, RepoMapper repos, DocumentMapper docs,
                         SettingsMapper settings, Sanitizer sanitizer, LlmRouter llm, ObjectMapper om, AppProperties app,
                         dev.logcraft.config.RuntimeConfig cfg) {
        this.cfg = cfg;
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
                Path f = root.resolve(stale);
                Files.delete(f);
                cache.remove(stale + ".src");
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
                    result.status = "PUSHED";
                    result.message = "바뀐 내용은 없고, 지난번에 올리지 못한 커밋을 push 했습니다";
                } else {
                    result.status = "NO_CHANGE";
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
            result.message = explainGitError(e.getMessage(), cfg.exportPath());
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
        // 문서: 종류·기간마다 가장 최근 것 하나 (최신순으로 오므로 처음 본 것을 쓴다)
        Map<String, String> folders = new HashMap<>();
        for (DocumentTypes.Kind k : types.list()) folders.put(k.code(), k.folder());
        for (Document d : docs.findAll()) {
            String folder = folders.getOrDefault(d.type, d.type.toLowerCase());
            String name = d.periodFrom == null ? "all" : d.periodFrom + "_" + d.periodTo;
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
