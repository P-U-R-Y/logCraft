package dev.logcraft.service;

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

    private final dev.logcraft.config.RuntimeConfig cfg;

    private final RepoMapper repos;
    private final HookInstaller hooks;
    private final AppProperties app;

    public RepoService(RepoMapper repos, HookInstaller hooks, AppProperties app, dev.logcraft.config.RuntimeConfig cfg) {
        this.cfg = cfg;
        this.repos = repos;
        this.hooks = hooks;
        this.app = app;
    }

    public Repo register(Repo r) throws IOException {
        if (r.localPath == null || r.localPath.isBlank()) throw new IllegalArgumentException("경로를 입력하세요");
        String workTree = GitScanner.workTreeOf(r.localPath.trim());
        String norm = PathNormalizer.normalize(workTree);
        if (norm.equals(PathNormalizer.normalize(cfg.exportPath()))) {
            throw new IllegalArgumentException("내보내기 저장소는 분석 대상으로 등록할 수 없습니다. 등록하면 내보내기 커밋이 다시 분석돼 무한 반복됩니다.");
        }
        r.localPath = workTree.replace('\\', '/');
        if (r.name == null || r.name.isBlank()) r.name = new java.io.File(workTree).getName();
        if (r.exportName == null || r.exportName.isBlank()) r.exportName = new java.io.File(workTree).getName();
        r.exportName = slug(r.exportName);
        repos.insert(r);
        return r;
    }

    public void update(Repo r) {
        r.exportName = slug(r.exportName);
        repos.update(r);
    }

    public String installHook(long id) throws IOException {
        Repo r = dev.logcraft.support.NotFoundException.require(repos.find(id), "저장소");
        HookInstaller.Result res = hooks.install(r.localPath);
        repos.setHookInstalled(id, true);
        return res.message();
    }

    public void uninstallHook(long id) throws IOException {
        Repo r = dev.logcraft.support.NotFoundException.require(repos.find(id), "저장소");
        hooks.uninstall(r.localPath);
        repos.setHookInstalled(id, false);
    }

    static String slug(String s) {
        if (s == null) return null;
        String t = s.trim().toLowerCase().replaceAll("[^a-z0-9가-힣._-]+", "-").replaceAll("-{2,}", "-");
        return t.replaceAll("^-|-$", "");
    }
}
