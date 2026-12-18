package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.Repo;
import dev.logcraft.service.RepoService;
import dev.logcraft.service.ScanService;
import dev.logcraft.service.SettingsService;
import dev.logcraft.service.SetupService;
import dev.logcraft.support.UserMessages;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.List;

/** 저장소 화면: 찾아서 등록, 고치기, 스캔·훅, 대기 커밋 건너뛰기 */
@Controller
public class RepoPageController {

    private final RepoService repoService;
    private final ScanService scanService;
    private final SetupService setup;
    private final SettingsService settings;
    private final RuntimeConfig cfg;

    public RepoPageController(RepoService repoService, ScanService scanService, SetupService setup,
                              SettingsService settings, RuntimeConfig cfg) {
        this.repoService = repoService;
        this.scanService = scanService;
        this.setup = setup;
        this.settings = settings;
        this.cfg = cfg;
    }

    @GetMapping("/repos")
    public String repos(@RequestParam(required = false) String discover, Model m) {
        List<Repo> all = repoService.list();
        m.addAttribute("repos", all);
        m.addAttribute("skipped", repoService.skippedCounts(all));
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("exportPath", cfg.exportPath());
        m.addAttribute("commonParents", setup.commonParents());
        m.addAttribute("discover", discover == null ? "" : discover);
        if (discover != null && !discover.isBlank()) {
            try {
                m.addAttribute("found", setup.discover(discover));
            } catch (Exception e) {
                m.addAttribute("error", UserMessages.of(e));
            }
        }
        m.addAttribute("emailSuggestions", setup.suggestEmails());
        m.addAttribute("page", "repos");
        return "repos";
    }

    @PostMapping("/repos/bulk")
    public String registerBulk(@RequestParam(name = "paths", required = false) List<String> paths,
                               @RequestParam(defaultValue = "false") boolean installHook,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate backfillFrom,
                               RedirectAttributes ra) {
        if (paths == null || paths.isEmpty()) {
            ra.addFlashAttribute("error", "등록할 저장소를 고르세요");
            return "redirect:/repos";
        }
        return Flash.act(ra, "/repos", () -> {
            SetupService.BulkResult r = setup.registerAll(paths, installHook, backfillFrom);
            for (Long id : r.registeredIds()) scanService.scanAndAnalyzeAsync(id);
            String msg = "저장소 " + r.registered() + "개를 등록했습니다. 백그라운드에서 스캔합니다.";
            if (r.autoEmail() != null) msg += " 본인 이메일로 " + r.autoEmail() + " 을(를) 등록했습니다 (설정에서 바꿀 수 있어요).";
            if (!r.errors().isEmpty()) msg += " 실패: " + String.join(" / ", r.errors());
            return msg;
        });
    }

    @PostMapping("/repos/{id}/skip")
    public String skipBefore(@PathVariable long id,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate before,
                             RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> "대기 커밋 " + setup.skipBefore(id, before) + "개를 건너뛰었습니다. 앞으로 " + before
                + " 이후 커밋만 분석합니다");
    }

    @PostMapping("/repos/{id}/unskip")
    public String unskip(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> {
            int n = setup.unskip(id);
            scanService.scanAndAnalyzeAsync(id);
            return "건너뛴 커밋 " + n + "개를 다시 분석 대기로 돌렸습니다. 과거 커밋도 다시 모읍니다";
        });
    }

    @PostMapping("/repos")
    public String register(@ModelAttribute RepoForm f, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> {
            Repo r = f.toRepo();
            repoService.register(r);
            String hook = f.installHook ? " / " + repoService.installHook(r.id) : "";
            String auto = setup.autoRegisterEmail(r.localPath);
            scanService.scanAndAnalyzeAsync(r.id);
            return "등록했습니다: " + r.name + hook + " — 백그라운드에서 스캔을 시작합니다"
                    + (auto == null ? "" : ". 본인 이메일로 " + auto + " 을(를) 등록했습니다");
        });
    }

    @PostMapping("/repos/{id}/update")
    public String updateRepo(@PathVariable long id, @ModelAttribute RepoForm f, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> {
            repoService.update(id, f.toRepo());
            return "저장했습니다";
        });
    }

    @PostMapping("/repos/{id}/scan")
    public String scan(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> scanService.scan(id).message());
    }

    @PostMapping("/repos/{id}/hook")
    public String hook(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> repoService.installHook(id));
    }

    @PostMapping("/repos/{id}/unhook")
    public String unhook(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> {
            repoService.uninstallHook(id);
            return "훅을 제거했습니다";
        });
    }

    @PostMapping("/repos/{id}/toggle")
    public String toggle(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> repoService.toggleActive(id) ? "활성화했습니다" : "비활성화했습니다");
    }

    @PostMapping("/repos/{id}/delete")
    public String deleteRepo(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> {
            repoService.delete(id);
            return "저장소와 그 분석 기록을 지웠습니다";
        });
    }

    public static class RepoForm {
        public String name;
        public String localPath;
        public String projectName;
        public String clientName;
        public String exportName;
        public String myRole;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        public LocalDate periodStart;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        public LocalDate periodEnd;
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        public LocalDate backfillFrom;
        public boolean installHook;

        public void setName(String v) { name = v; }
        public void setLocalPath(String v) { localPath = v; }
        public void setProjectName(String v) { projectName = v; }
        public void setClientName(String v) { clientName = v; }
        public void setExportName(String v) { exportName = v; }
        public void setMyRole(String v) { myRole = v; }
        public void setPeriodStart(LocalDate v) { periodStart = v; }
        public void setPeriodEnd(LocalDate v) { periodEnd = v; }
        public void setBackfillFrom(LocalDate v) { backfillFrom = v; }
        public void setInstallHook(boolean v) { installHook = v; }

        Repo toRepo() {
            Repo r = new Repo();
            r.name = Flash.blank(name);
            r.localPath = localPath;
            r.projectName = Flash.blank(projectName);
            r.clientName = Flash.blank(clientName);
            r.exportName = Flash.blank(exportName);
            r.myRole = Flash.blank(myRole);
            r.periodStart = periodStart;
            r.periodEnd = periodEnd;
            r.backfillFrom = backfillFrom;
            return r;
        }
    }
}
