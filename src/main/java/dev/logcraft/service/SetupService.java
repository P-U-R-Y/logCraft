package dev.logcraft.service;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.support.NotFoundException;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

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
                GitScanner.IdentityHints h = GitScanner.identityHints(r.localPath, 300);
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
            if (!known.contains(e) && !e.contains("noreply") && !e.contains("bot")) {
                out.add(new EmailSuggestion(e, configured.getOrDefault(e, false), n[0], new ArrayList<>(where.get(e))));
            }
        });
        // git 설정에 적힌 이메일(=이 PC의 나)이 먼저, 그다음 커밋이 많은 순
        out.sort(Comparator.comparing((EmailSuggestion s) -> !s.configured()).thenComparing(s -> -s.commits()));
        return out.size() > 8 ? out.subList(0, 8) : out;
    }

    /** 아직 이메일이 하나도 없으면 그 저장소의 git 설정 이메일을 본인 이메일로 등록. 등록한 이메일을 돌려줌 */
    public String autoRegisterEmail(String repoPath) {
        if (!settings.authorEmails().isEmpty()) return null;
        try {
            String e = GitScanner.identityHints(repoPath, 1).configEmail();
            if (e != null && e.contains("@")) {
                settings.addAuthorEmail(e);
                return e;
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    // ------------------------------------------------------------ 폴더에서 저장소 찾기
    public record Found(String path, String name, boolean registered, boolean isExportRepo) {}

    public List<Found> discover(String parent) {
        if (parent == null || parent.isBlank()) return List.of();
        File root = new File(parent.trim());
        if (!root.isDirectory()) throw new IllegalArgumentException("폴더가 없습니다: " + parent);
        Set<String> registered = new HashSet<>();
        for (Repo r : repos.findAll()) registered.add(PathNormalizer.normalize(r.localPath));
        String export = PathNormalizer.normalize(cfg.exportPath());
        List<Found> out = new ArrayList<>();
        for (File f : GitScanner.findRepositories(root, 3, 200)) {
            String norm = PathNormalizer.normalize(f.getAbsolutePath());
            out.add(new Found(f.getAbsolutePath().replace('\\', '/'), f.getName(), registered.contains(norm), norm.equals(export)));
        }
        return out;
    }

    /** 자주 쓰는 프로젝트 상위 폴더 중 실제로 있는 것 */
    public List<String> commonParents() {
        String home = System.getProperty("user.home");
        List<String> candidates = List.of(home + "/IdeaProjects", home + "/workspace", home + "/git", home + "/source/repos",
                home + "/Projects", home + "/dev", "C:/workspace", "C:/dev", "C:/projects", "D:/workspace", "D:/dev");
        List<String> out = new ArrayList<>();
        for (String c : candidates) if (new File(c).isDirectory()) out.add(c.replace('\\', '/'));
        return out;
    }

    public record BulkResult(List<Long> registeredIds, List<String> errors, String autoEmail) {
        public int registered() {
            return registeredIds.size();
        }
    }

    public BulkResult registerAll(List<String> paths, boolean installHook, LocalDate backfillFrom) {
        List<Long> ok = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        String autoEmail = null;
        for (String p : paths) {
            try {
                Repo r = new Repo();
                r.localPath = p;
                r.exportName = new File(p).getName();
                r.backfillFrom = backfillFrom;
                repoService.register(r);
                if (installHook) repoService.installHook(r.id);
                if (autoEmail == null) autoEmail = autoRegisterEmail(r.localPath);
                ok.add(r.id);
            } catch (Exception e) {
                errors.add(new File(p).getName() + ": " + e.getMessage());
            }
        }
        return new BulkResult(ok, errors, autoEmail);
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
