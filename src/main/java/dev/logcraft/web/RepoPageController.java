package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.Repo;
import dev.logcraft.service.JobService;
import dev.logcraft.service.RepoService;
import dev.logcraft.service.ScanService;
import dev.logcraft.service.SettingsService;
import dev.logcraft.service.SetupService;
import dev.logcraft.support.UserMessages;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 저장소 화면: 찾아서 등록, 고치기, 스캔·훅, 대기 커밋 건너뛰기 */
@Controller
public class RepoPageController {

    private final RepoService repoService;
    private final ScanService scanService;
    private final SetupService setup;
    private final SettingsService settings;
    private final RuntimeConfig cfg;
    private final JobService jobs;

    public RepoPageController(RepoService repoService, ScanService scanService, SetupService setup,
                              SettingsService settings, RuntimeConfig cfg, JobService jobs) {
        this.jobs = jobs;
        this.repoService = repoService;
        this.scanService = scanService;
        this.setup = setup;
        this.settings = settings;
        this.cfg = cfg;
    }

    static final int PAGE_SIZE = 20;

    @GetMapping("/repos")
    public String repos(@RequestParam(required = false) String discover, @RequestParam(required = false) String q,
                        @RequestParam(required = false) String state, @RequestParam(required = false) Integer page, Model m) {
        Page<Repo> pg = Page.load(page, PAGE_SIZE, repoService.count(q, state), (limit, offset) -> repoService.page(q, state, limit, offset));
        m.addAttribute("pg", pg);
        m.addAttribute("repos", pg.items());
        m.addAttribute("repoCount", repoService.count(null, null));
        m.addAttribute("q", Flash.nz(q));
        m.addAttribute("state", Flash.nz(state));
        m.addAttribute("skipped", repoService.skippedCounts(pg.items()));
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("exportPath", cfg.exportPath());
        m.addAttribute("commonParents", setup.commonParents());
        m.addAttribute("discover", Flash.nz(discover));
        m.addAttribute("defaultBackfill", LocalDate.now().minusMonths(2));
        if (Flash.blank(discover) != null) {
            try {
                m.addAttribute("discovery", setup.discover(discover));
            } catch (Exception e) {
                m.addAttribute("error", UserMessages.of(e));
            }
        } else {
            m.addAttribute("nearby", setup.nearby());
        }
        m.addAttribute("emailSuggestions", setup.suggestEmails());
        m.addAttribute("page", "repos");
        return "repos";
    }

    /** @param form 경로에 쉼표가 있어도 나뉘지 않게 값을 그대로 받는다 (List 로 바로 받으면 한 개일 때 쉼표로 쪼갠다) */
    @PostMapping("/repos/bulk")
    public String registerBulk(@RequestParam MultiValueMap<String, String> form,
                               @RequestParam(defaultValue = "false") boolean installHook,
                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate backfillFrom,
                               RedirectAttributes ra) {
        List<String> paths = form.getOrDefault("paths", List.of());
        return Flash.act(ra, "/repos", () -> {
            if (paths.isEmpty()) throw new IllegalArgumentException("등록할 저장소를 고르세요");
            SetupService.BulkResult r = setup.registerAll(paths, installHook, backfillFrom);
            if (!r.errors().isEmpty()) ra.addFlashAttribute("error", "등록하지 못한 것 " + r.errors().size() + "개: " + String.join(" / ", r.errors()));
            if (r.registered() == 0) return null;
            scanInBackground(r.registeredIds());
            return "저장소 " + r.registered() + "개를 등록했습니다. 커밋을 모으는 중이고, 진행 상황은 화면 위쪽에 보입니다"
                    + (r.emails().isEmpty() ? "" : ". 본인 이메일로 " + String.join(", ", r.emails()) + " 을(를) 등록했습니다");
        });
    }

    /** 여러 저장소를 하나씩 스캔하며 몇 개째인지 보여 준다. 분석은 1분마다 도는 자동 분석이 이어서 한다 */
    private void scanInBackground(List<Long> ids) {
        jobs.submit("저장소 " + ids.size() + "개에서 커밋 모으기", p -> {
            p.total(ids.size());
            p.resultUrl("/timeline");
            int added = 0;
            for (Long id : ids) {
                ScanService.ScanSummary s = scanService.scan(id);
                added += s.added();
                p.step(s.repo());
            }
            return "새 커밋 " + added + "개를 모았습니다. 분석은 하루 한도 안에서 알아서 이어집니다";
        });
    }

    /** 목록에서 고른 저장소를 한 번에 */
    @PostMapping("/repos/selected")
    public String selected(@RequestParam String action, @RequestParam(name = "ids", required = false) List<Long> ids, RedirectAttributes ra) {
        return Flash.act(ra, "/repos", () -> {
            if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("저장소를 하나 이상 고르세요");
            if ("scan".equals(action)) {
                scanInBackground(ids);
                return "저장소 " + ids.size() + "개를 스캔합니다";
            }
            List<String> errors = new ArrayList<>();
            for (Long id : ids) {
                try {
                    switch (action) {
                        case "hook-on" -> repoService.installHook(id);
                        case "hook-off" -> repoService.uninstallHook(id);
                        case "activate" -> repoService.setActive(id, true);
                        case "deactivate" -> repoService.setActive(id, false);
                        default -> throw new IllegalArgumentException("모르는 동작입니다: " + action);
                    }
                } catch (Exception e) {
                    errors.add(repoService.require(id).name + ": " + UserMessages.of(e));
                }
            }
            if (!errors.isEmpty()) ra.addFlashAttribute("error", "바꾸지 못한 것 " + errors.size() + "개: " + String.join(" / ", errors));
            return errors.size() == ids.size() ? null : "저장소 " + (ids.size() - errors.size()) + "개를 바꿨습니다";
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
