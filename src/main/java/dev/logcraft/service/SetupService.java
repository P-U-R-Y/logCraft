package dev.logcraft.service;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.CliProcess;
import dev.logcraft.support.NotFoundException;
import dev.logcraft.support.UserMessages;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.Repo;
import dev.logcraft.git.GitScanner;
import dev.logcraft.git.PathNormalizer;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 처음 설정을 쉽게: 본인 이메일 제안, 폴더에서 저장소 찾기, 대기 커밋 줄이기 */
@Service
public class SetupService {

    private final RuntimeConfig cfg;

    private static final Logger log = LoggerFactory.getLogger(SetupService.class);

    private final RepoMapper repos;
    private final SettingsMapper settings;
    private final CommitMapper commits;
    private final RepoService repoService;
    private final AppProperties app;

    public SetupService(RepoMapper repos, SettingsMapper settings, CommitMapper commits, RepoService repoService,
                        AppProperties app, RuntimeConfig cfg) {
        this.cfg = cfg;
        this.repos = repos;
        this.settings = settings;
        this.commits = commits;
        this.repoService = repoService;
        this.app = app;
    }

    // ------------------------------------------------------------ 이메일 제안
    public record EmailSuggestion(String email, boolean configured, int commits, List<String> repos) {}

    /** 등록한 저장소들의 git 설정 이메일과 최근 작성자 중, 아직 등록하지 않은 것 */
    public List<EmailSuggestion> suggestEmails() {
        Set<String> known = new HashSet<>(settings.authorEmails());
        Map<String, int[]> count = new LinkedHashMap<>();
        Map<String, Boolean> configured = new HashMap<>();
        Map<String, Set<String>> where = new HashMap<>();
        for (Repo r : repos.findAll()) {
            try {
                GitScanner.IdentityHints h = hints(r.localPath);
                if (h.configEmail() != null) {
                    configured.put(h.configEmail(), true);
                    count.computeIfAbsent(h.configEmail(), k -> new int[1]);
                    where.computeIfAbsent(h.configEmail(), k -> new TreeSet<>()).add(r.name);
                }
                h.authorCounts().forEach((e, n) -> {
                    count.computeIfAbsent(e, k -> new int[1])[0] += n;
                    where.computeIfAbsent(e, k -> new TreeSet<>()).add(r.name);
                });
            } catch (Exception e) {
                log.debug("identity hints failed for {}: {}", r.name, e.getMessage());
            }
        }
        List<EmailSuggestion> out = new ArrayList<>();
        count.forEach((e, n) -> {
            // GitHub noreply 주소라도 이 PC 의 git 설정에 적혀 있으면 내 것이다
            boolean mine = configured.getOrDefault(e, false);
            if (!known.contains(e) && (mine || !e.contains("noreply") && !e.contains("bot"))) {
                out.add(new EmailSuggestion(e, mine, n[0], new ArrayList<>(where.get(e))));
            }
        });
        // git 설정에 적힌 이메일(=이 PC의 나)이 먼저, 그다음 커밋이 많은 순
        out.sort(Comparator.comparing((EmailSuggestion s) -> !s.configured()).thenComparing(s -> -s.commits()));
        return out.size() > 8 ? out.subList(0, 8) : out;
    }

    private record CachedHints(long at, GitScanner.IdentityHints hints) {}

    private static final long HINTS_MILLIS = 10 * 60_000L;
    private final Map<String, CachedHints> hintCache = new ConcurrentHashMap<>();

    /** 저장소마다 최근 커밋 300개를 읽는 일이라, 화면을 열 때마다 되풀이하지 않게 10분 동안 기억한다 */
    private GitScanner.IdentityHints hints(String path) throws IOException {
        CachedHints c = hintCache.get(path);
        long now = System.currentTimeMillis();
        if (c == null || now - c.at() > HINTS_MILLIS) {
            c = new CachedHints(now, GitScanner.identityHints(path, 300));
            hintCache.put(path, c);
        }
        return c.hints();
    }

    /**
     * 그 저장소의 git 설정 이메일을 본인 이메일로 등록한다. 새로 등록했으면 그 이메일을 돌려준다.
     * 이 PC 의 git 설정에 적힌 이메일은 내 것이고, 회사·개인 저장소마다 다를 수 있어 저장소마다 확인한다
     */
    public String autoRegisterEmail(String repoPath) {
        try {
            String e = GitScanner.identityHints(repoPath, 1).configEmail();
            if (e != null && e.contains("@") && !settings.authorEmails().contains(e)) {
                settings.addAuthorEmail(e);
                return e;
            }
        } catch (Exception ex) {
            log.debug("no git email in {}: {}", repoPath, ex.getMessage());
        }
        return null;
    }

    // ------------------------------------------------------------ 폴더에서 저장소 찾기
    static final int FIND_DEPTH = 3, FIND_LIMIT = 300;

    /**
     * @param folder 고른 폴더부터의 상대 경로 (이름이 같은 저장소를 구분한다)
     * @param mine 최근 커밋 300개 가운데 내 커밋
     * @param suggested 미리 골라 둘지: 아직 등록하지 않았고 내 커밋이 있는 보통 저장소
     */
    public record Found(String path, String name, String folder, boolean registered, boolean isExportRepo, GitScanner.Kind kind, int mine, boolean suggested) {
        public boolean selectable() {
            return !registered && !isExportRepo && kind != GitScanner.Kind.WORKTREE;
        }
    }

    public record Discovery(List<Found> found, boolean truncated) {
        public long selectable() {
            return found.stream().filter(Found::selectable).count();
        }
    }

    public Discovery discover(String parent) {
        Path root = CliProcess.toPath(unquote(parent));
        if (root == null || !Files.isDirectory(root)) throw new IllegalArgumentException("폴더가 없습니다: " + parent);
        Set<String> registered = registeredPaths();
        String export = PathNormalizer.normalize(cfg.exportPath());
        Set<String> emails = new HashSet<>(settings.authorEmails());
        List<File> files = GitScanner.findRepositories(root.toFile(), FIND_DEPTH, FIND_LIMIT);
        List<Found> out = new ArrayList<>(files.parallelStream().map(f -> {
            String norm = PathNormalizer.normalize(f.getAbsolutePath());
            boolean known = registered.contains(norm), exp = norm.equals(export);
            GitScanner.Kind kind = GitScanner.kindOf(f);
            int mine = known || exp || kind == GitScanner.Kind.WORKTREE ? 0 : myCommits(f, emails);
            String rel = root.toAbsolutePath().relativize(f.toPath().toAbsolutePath()).toString().replace('\\', '/');
            return new Found(f.getAbsolutePath().replace('\\', '/'), f.getName(), rel.isEmpty() ? "." : rel, known, exp, kind, mine,
                    mine > 0 && kind == GitScanner.Kind.NORMAL);
        }).toList());
        out.sort(Comparator.comparing((Found f) -> !f.selectable()).thenComparing(f -> !f.suggested()));  // 고를 수 있는 것부터 (그 안은 이름순 그대로)
        return new Discovery(out, files.size() >= FIND_LIMIT);
    }

    private int myCommits(File repo, Set<String> emails) {
        try {
            GitScanner.IdentityHints h = hints(repo.getAbsolutePath());
            return h.authorCounts().entrySet().stream().filter(e -> emails.contains(e.getKey()) || e.getKey().equals(h.configEmail())).mapToInt(Map.Entry::getValue).sum();
        } catch (Exception e) {
            return 0;
        }
    }

    private Set<String> registeredPaths() {
        Set<String> out = new HashSet<>();
        for (Repo r : repos.findAll()) out.add(PathNormalizer.normalize(r.localPath));
        return out;
    }

    /** 탐색기의 '경로로 복사'는 큰따옴표로 감싼다 */
    static String unquote(String s) {
        return s == null ? null : s.trim().replaceAll("^\"|\"$", "");
    }

    /** 등록한 저장소와 같은 폴더에 있지만 아직 등록하지 않은 저장소들 */
    public record Nearby(String parent, List<String> names) {}

    /** 새로 만든·받은 저장소를 알아채게 한다. 바로 옆 폴더만 봐서 화면을 열 때마다 해도 가볍다 */
    public List<Nearby> nearby() {
        Set<String> registered = registeredPaths();
        String export = PathNormalizer.normalize(cfg.exportPath());
        List<Nearby> out = new ArrayList<>();
        for (String parent : registeredParents()) {
            File[] children = new File(parent).listFiles(File::isDirectory);
            if (children == null) continue;
            List<String> names = new ArrayList<>();
            for (File c : children) {
                if (!new File(c, ".git").exists() || GitScanner.kindOf(c) != GitScanner.Kind.NORMAL) continue;
                String norm = PathNormalizer.normalize(c.getAbsolutePath());
                if (!registered.contains(norm) && !norm.equals(export)) names.add(c.getName());
            }
            Collections.sort(names);
            if (!names.isEmpty()) out.add(new Nearby(parent, names));
        }
        return out;
    }

    /** 등록한 저장소들이 모여 있는 폴더 (많이 든 순, 최대 5곳) */
    private List<String> registeredParents() {
        Map<String, Integer> count = new TreeMap<>();
        for (Repo r : repos.findAll()) {
            String p = new File(r.localPath).getParent();
            if (p != null) count.merge(p.replace('\\', '/'), 1, Integer::sum);
        }
        // 모아 둔 폴더 자체를 등록했으면 그 위 폴더(C:/ 등)에는 하나뿐이다. 거기까지 뒤지면 상관없는 것이 나온다
        int min = count.values().stream().anyMatch(n -> n > 1) ? 2 : 1;
        return count.entrySet().stream().filter(e -> e.getValue() >= min).sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(5).map(Map.Entry::getKey).toList();
    }

    /** 바로 찾기 버튼: 이미 등록한 저장소들의 폴더, 그다음 자주 쓰는 프로젝트 폴더 중 실제로 있는 것 */
    public List<String> commonParents() {
        String home = System.getProperty("user.home");
        List<String> candidates = List.of(home + "/IdeaProjects", home + "/workspace", home + "/git", home + "/source/repos",
                home + "/Projects", home + "/dev", "C:/workspace", "C:/dev", "C:/projects", "D:/workspace", "D:/dev");
        Set<String> out = new LinkedHashSet<>(registeredParents());
        for (String c : candidates) if (new File(c).isDirectory()) out.add(c.replace('\\', '/'));
        return List.copyOf(out);
    }

    public record BulkResult(List<Long> registeredIds, List<String> errors, List<String> emails) {
        public int registered() {
            return registeredIds.size();
        }
    }

    /** 여러 저장소를 한 번에 등록한다. 하나가 안 돼도 나머지는 계속한다 */
    public BulkResult registerAll(List<String> paths, boolean installHook, LocalDate backfillFrom) {
        List<Long> ok = new ArrayList<>();
        List<String> errors = new ArrayList<>(), emails = new ArrayList<>();
        Set<String> names = new HashSet<>(), exportNames = new HashSet<>();
        for (Repo r : repos.findAll()) {
            names.add(r.name);
            exportNames.add(r.exportName);
        }
        for (String p : paths) {
            File dir = new File(p);
            try {
                Repo r = new Repo();
                r.localPath = p;
                r.name = dir.getName();
                // team-a/backend 와 team-b/backend: 이름이 같으면 목록에서 구분되지 않고, 내보낼 때 한 파일로 섞인다
                if ((names.contains(r.name) || exportNames.contains(RepoService.exportName(r.name))) && dir.getParentFile() != null) {
                    r.name = dir.getParentFile().getName() + "/" + dir.getName();
                }
                r.exportName = r.name;
                r.backfillFrom = backfillFrom;
                repoService.register(r);
                names.add(r.name);
                exportNames.add(r.exportName);
                ok.add(r.id);
                String email = autoRegisterEmail(r.localPath);
                if (email != null) emails.add(email);
                if (installHook) repoService.installHook(r.id);
            } catch (Exception e) {
                errors.add(dir.getName() + ": " + UserMessages.of(e));
            }
        }
        return new BulkResult(ok, errors, emails);
    }

    // ------------------------------------------------------------ 대기 커밋 줄이기
    /** 이 날짜 이전의 대기·실패 커밋을 건너뛰고, 다음 스캔도 이 날짜부터 하게 한다 */
    public int skipBefore(long repoId, LocalDate before) {
        if (before == null) throw new IllegalArgumentException("날짜를 고르세요");
        int n = commits.skipPendingBefore(repoId, before.atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime());
        Repo r = NotFoundException.require(repos.find(repoId), "저장소");
        if (r.backfillFrom == null || r.backfillFrom.isBefore(before)) {
            r.backfillFrom = before;
            repos.update(r);
        }
        return n;
    }

    /** 날짜 기준으로 건너뛴 커밋을 다시 분석 대기로, 백필 날짜도 비운다 */
    public int unskip(long repoId) {
        Repo r = NotFoundException.require(repos.find(repoId), "저장소");
        r.backfillFrom = null;
        repos.update(r);
        return commits.unskip(repoId);
    }
}
