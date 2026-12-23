package dev.logcraft.service;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.LoggerFactory;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.CliProcess;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.support.NotFoundException;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.Repo;
import dev.logcraft.git.GitScanner;
import dev.logcraft.git.HookInstaller;
import dev.logcraft.git.PathNormalizer;
import dev.logcraft.mapper.RepoMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;

@Service
public class RepoService {

    private final RuntimeConfig cfg;

    private final RepoMapper repos;
    private final HookInstaller hooks;
    private final AppProperties app;
    private final CommitMapper commits;

    public RepoService(RepoMapper repos, HookInstaller hooks, AppProperties app, RuntimeConfig cfg,
                       CommitMapper commits) {
        this.commits = commits;
        this.cfg = cfg;
        this.repos = repos;
        this.hooks = hooks;
        this.app = app;
    }

    // DB 열 길이(V1)와 맞춘다. 넘으면 DB 오류 대신 무엇을 고치면 되는지 알려 준다
    static final int NAME_MAX = 200, PATH_MAX = 1000, ROLE_MAX = 500, EXPORT_NAME_MAX = 100;

    /** Windows 에서 파일 이름으로 쓸 수 없는 이름 (내보내기 파일 projects/{외부용 이름}.md) */
    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    public List<Repo> list() {
        return repos.findAll();
    }

    /** @param state 비우면 전체, pending(대기 있음) / nohook(훅 없음) / inactive(비활성) */
    public List<Repo> page(String q, String state, int limit, int offset) {
        return repos.findPage(like(q), state, limit, offset);
    }

    public long count(String q, String state) {
        return repos.count(like(q), state);
    }

    /** LIKE 의 특수 문자는 글자 그대로 찾는다 */
    static String like(String q) {
        return q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    public List<Repo> listActive() {
        return repos.findActive();
    }

    public Repo require(long id) {
        return NotFoundException.require(repos.find(id), "저장소");
    }

    /** 저장소별로 '이 날짜 이전은 분석하지 않음'으로 건너뛴 커밋 수 */
    public Map<Long, Integer> skippedCounts(List<Repo> list) {
        Map<Long, Integer> out = new HashMap<>();
        for (Repo r : list) out.put(r.id, commits.countSkippedByDate(r.id));
        return out;
    }

    /** 활성·비활성을 바꾼다. @return 바꾼 뒤 활성이면 true */
    public boolean toggleActive(long id) {
        Repo r = require(id);
        repos.setActive(id, !r.active);
        return !r.active;
    }

    public void setActive(long id, boolean active) {
        require(id);
        repos.setActive(id, active);
    }

    /** 저장소와 그 분석 기록을 지운다. 훅은 지울 수 있으면 지운다(폴더가 이미 없어도 기록은 지운다) */
    public void delete(long id) {
        require(id);
        try {
            uninstallHook(id);
        } catch (Exception e) {
            LoggerFactory.getLogger(RepoService.class).info("hook not removed for repo {}: {}", id, e.toString());
        }
        repos.delete(id);
    }

    public Repo register(Repo r) throws IOException {
        if (r.localPath == null || r.localPath.isBlank()) throw new IllegalArgumentException("저장소 폴더 경로를 입력하세요");
        String path = SetupService.unquote(r.localPath);
        if (path.length() > PATH_MAX) throw new IllegalArgumentException("경로가 너무 깁니다 (" + PATH_MAX + "자 이하)");
        Path dir = CliProcess.toPath(path);
        if (dir == null || !Files.isDirectory(dir)) {
            throw new IllegalArgumentException("폴더가 없습니다: " + path + " (탐색기 주소 표시줄의 경로를 그대로 붙여 넣어 보세요)");
        }
        String workTree;
        try {
            workTree = GitScanner.workTreeOf(path);
        } catch (IOException e) {
            throw new IllegalArgumentException("git 저장소가 아닙니다: " + path + " (git clone 이나 git init 을 한 폴더를 고르세요)");
        }
        String norm = PathNormalizer.normalize(workTree);
        if (norm.equals(PathNormalizer.normalize(cfg.exportPath()))) {
            throw new IllegalArgumentException("내보내기 저장소는 분석 대상으로 등록할 수 없습니다. 등록하면 내보내기 커밋이 다시 분석돼 무한 반복됩니다.");
        }
        for (Repo existing : repos.findAll()) {
            if (norm.equals(PathNormalizer.normalize(existing.localPath))) {
                throw new IllegalArgumentException("이미 등록한 저장소입니다: " + existing.name
                        + (path.equals(workTree) ? "" : " (고른 폴더는 이 저장소 안의 하위 폴더입니다)"));
            }
        }
        r.localPath = workTree.replace('\\', '/');
        String folder = new File(workTree).getName();
        normalize(r, folder);
        repos.insert(r);
        return r;
    }

    /** 화면에서 고친 값으로 바꾼다. 경로·활성 여부·스캔 기록은 그대로 둔다 */
    public void update(long id, Repo changes) {
        Repo current = NotFoundException.require(repos.find(id), "저장소");
        changes.id = id;
        changes.active = current.active;
        if (changes.name == null || changes.name.isBlank()) changes.name = current.name;
        normalize(changes, current.exportName);
        repos.update(changes);
    }

    /**
     * 저장 전 공통 정리·검증: 앞뒤 공백, 길이, 기간 순서, 외부용 이름.
     * @param fallbackExportName 외부용 이름을 비웠거나 정리하고 나니 남는 글자가 없을 때 쓸 이름
     */
    void normalize(Repo r, String fallbackExportName) {
        r.name = trimOrNull(r.name);
        if (r.name == null) r.name = fallbackExportName;
        r.projectName = trimOrNull(r.projectName);
        r.clientName = trimOrNull(r.clientName);
        r.myRole = trimOrNull(r.myRole);
        max("표시 이름", r.name, NAME_MAX);
        max("프로젝트명", r.projectName, NAME_MAX);
        max("고객사명", r.clientName, NAME_MAX);
        max("내 역할", r.myRole, ROLE_MAX);
        if (r.periodStart != null && r.periodEnd != null && r.periodStart.isAfter(r.periodEnd)) {
            throw new IllegalArgumentException("참여 시작(" + r.periodStart + ")이 참여 종료(" + r.periodEnd + ")보다 늦습니다");
        }
        if (r.backfillFrom != null && r.backfillFrom.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("모으기 시작할 날짜는 오늘이나 그 이전이어야 합니다");
        }
        r.exportName = exportName(r.exportName, fallbackExportName, r.name);
    }

    /** 외부용 이름: 파일 이름으로 안전하게. 정리하고 남는 게 없으면 다음 후보, 그래도 없으면 project */
    static String exportName(String... candidates) {
        for (String c : candidates) {
            String s = slug(c);
            if (s == null || s.isEmpty() || s.matches("[._-]+")) continue;
            if (s.length() > EXPORT_NAME_MAX) s = s.substring(0, EXPORT_NAME_MAX).replaceAll("[._-]+$", "");
            String base = s.contains(".") ? s.substring(0, s.indexOf('.')) : s;
            if (WINDOWS_RESERVED.contains(base)) s = s + "-project";
            return s;
        }
        return "project";
    }

    private static String trimOrNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static void max(String label, String value, int max) {
        if (value != null && value.length() > max) {
            throw new IllegalArgumentException(label + "은(는) " + max + "자 이하로 적어 주세요 (지금 " + value.length() + "자)");
        }
    }

    public String installHook(long id) throws IOException {
        Repo r = NotFoundException.require(repos.find(id), "저장소");
        HookInstaller.Result res = hooks.install(r.localPath);
        repos.setHookInstalled(id, true);
        return res.message();
    }

    /**
     * 훅을 설치한 저장소 가운데 예전 블록(접근 토큰 없음)이 남은 것을 새 블록으로 바꾼다. 시작할 때 부른다.
     * 바꾸지 않으면 토큰을 확인하는 서버가 예전 훅의 알림을 받지 않아 커밋이 바로 모이지 않는다 (30분 스캔으로는 모임)
     */
    public int upgradeHooks() {
        int n = 0;
        for (Repo r : repos.findAll()) {
            if (!r.hookInstalled) continue;
            try {
                if (!hooks.upToDate(r.localPath)) {
                    hooks.install(r.localPath);
                    n++;
                }
            } catch (Exception e) {
                LoggerFactory.getLogger(RepoService.class).warn("훅을 새 버전으로 바꾸지 못했습니다 ({}): {}", r.name, e.getMessage());
            }
        }
        return n;
    }

    public void uninstallHook(long id) throws IOException {
        Repo r = NotFoundException.require(repos.find(id), "저장소");
        hooks.uninstall(r.localPath);
        repos.setHookInstalled(id, false);
    }

    static String slug(String s) {
        if (s == null) return null;
        String t = s.trim().toLowerCase().replaceAll("[^a-z0-9가-힣._-]+", "-").replaceAll("-{2,}", "-");
        return t.replaceAll("^-|-$", "");
    }
}
