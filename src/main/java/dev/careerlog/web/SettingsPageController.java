package dev.careerlog.web;

import dev.careerlog.config.AppProperties;
import dev.careerlog.domain.*;
import dev.careerlog.llm.ClaudeCliEngine;
import dev.careerlog.llm.LlmRouter;
import dev.careerlog.llm.LlmTask;
import dev.careerlog.mapper.*;
import dev.careerlog.service.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.*;

/** 설정·백업·내보내기 */
@Controller
public class SettingsPageController {

    private final RepoMapper repos;
    private final CommitMapper commits;
    private final SettingsMapper settings;
    private final ScanService scanService;
    private final ExportService export;
    private final LlmRouter llm;
    private final Markdown md;
    private final ClaudeCliEngine claudeCli;
    private final SetupService setup;
    private final JobService jobs;
    private final dev.careerlog.config.RuntimeConfig cfg;
    private final BackupService backup;

    public SettingsPageController(RepoMapper repos, CommitMapper commits, SettingsMapper settings, ScanService scanService, ExportService export, LlmRouter llm, Markdown md, ClaudeCliEngine claudeCli, SetupService setup, JobService jobs, dev.careerlog.config.RuntimeConfig cfg, BackupService backup) {
        this.repos = repos;
        this.commits = commits;
        this.settings = settings;
        this.scanService = scanService;
        this.export = export;
        this.llm = llm;
        this.md = md;
        this.claudeCli = claudeCli;
        this.setup = setup;
        this.jobs = jobs;
        this.cfg = cfg;
        this.backup = backup;
    }

    @GetMapping("/settings")
    public String settings(Model m) {
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("emailSuggestions", setup.suggestEmails());
        m.addAttribute("rules", settings.maskRules());
        m.addAttribute("exports", settings.recentExports());
        m.addAttribute("engine", llm.describe());
        m.addAttribute("claudeCommand", claudeCli.describeCommand());
        m.addAttribute("cfg", cfg);
        m.addAttribute("engines", dev.careerlog.config.RuntimeConfig.ENGINES);
        m.addAttribute("backups", backup.list());
        m.addAttribute("backupDir", backup.directory().toString());
        m.addAttribute("oldPrompt", commits.countOldPrompt(Prompts.COMMIT_ANALYSIS.label()));
        m.addAttribute("prompts", Prompts.ALL);
        m.addAttribute("page", "settings");
        return "settings";
    }

    @PostMapping("/settings/emails")
    public String addEmail(@RequestParam String email, @RequestParam(defaultValue = "/settings") String back,
                           RedirectAttributes ra) {
        String target = Flash.localPath(back, "/settings");
        return Flash.act(ra, target, () -> {
            if (email == null || !email.contains("@")) throw new IllegalArgumentException("이메일 형식이 아닙니다");
            settings.addAuthorEmail(email.trim());
            for (Repo x : repos.findActive()) scanService.scanAndAnalyzeAsync(x.id);
            return "추가했습니다. 이 이메일로 작성된 커밋을 백그라운드에서 다시 모읍니다";
        });
    }

    @PostMapping("/settings/emails/delete")
    public String removeEmail(@RequestParam String email, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            settings.removeAuthorEmail(email);
            return "지웠습니다";
        });
    }

    @PostMapping("/settings/masks")
    public String addMask(@RequestParam String pattern, @RequestParam String replacement,
                          @RequestParam(defaultValue = "false") boolean isRegex, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            MaskRule r = new MaskRule();
            r.pattern = pattern;
            r.replacement = replacement;
            r.isRegex = isRegex;
            settings.addMaskRule(r);
            return "정제 규칙을 추가했습니다";
        });
    }

    @PostMapping("/settings/masks/{id}/delete")
    public String removeMask(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            settings.removeMaskRule(id);
            return "지웠습니다";
        });
    }

    @PostMapping("/settings/llm-test")
    public String llmTest(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            LlmRouter.Result r = llm.complete(LlmTask.PING, "OK 라고만 답하세요.", "연결 테스트");
            return "LLM 응답: " + (r.text().length() > 100 ? r.text().substring(0, 100) : r.text()) + " (" + r.model() + ")";
        });
    }

    @PostMapping("/settings/runtime")
    public String saveRuntime(@RequestParam Map<String, String> form, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            Map<String, String> v = new LinkedHashMap<>();
            for (String k : List.of("commit-engine", "writer-engine", "claude-path", "claude-model", "claude-commit-model",
                    "anthropic-model", "anthropic-commit-model", "ollama-base-url", "ollama-model", "batch-size",
                    "export-path", "export-time", "roles")) {
                if (form.containsKey(k)) v.put(k, form.get(k));
            }
            // 체크박스는 체크하지 않으면 값이 오지 않는다
            v.put("export-enabled", String.valueOf(form.containsKey("export-enabled")));
            v.put("export-push", String.valueOf(form.containsKey("export-push")));
            v.put("export-llm-rewrite", String.valueOf(form.containsKey("export-llm-rewrite")));
            for (String e : List.of("commit-engine", "writer-engine")) {
                if (v.get(e) != null && !dev.careerlog.config.RuntimeConfig.ENGINES.contains(v.get(e))) {
                    throw new IllegalArgumentException("알 수 없는 엔진: " + v.get(e));
                }
            }
            dev.careerlog.config.RuntimeConfig.validateClaudePath(v.get("claude-path"));
            String t = v.getOrDefault("export-time", "");
            if (!t.isBlank() && !t.matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException("내보내기 시각은 23:00 처럼 적어 주세요");
            String bs = v.getOrDefault("batch-size", "");
            if (!bs.isBlank() && !bs.matches("\\d{1,2}")) throw new IllegalArgumentException("한 번에 분석할 커밋 수는 1~50 사이 숫자로 적어 주세요");
            String path = v.getOrDefault("export-path", "");
            if (!path.isBlank()) {
                String norm = dev.careerlog.git.PathNormalizer.normalize(path);
                for (Repo r : repos.findAll()) {
                    if (norm.equals(dev.careerlog.git.PathNormalizer.normalize(r.localPath))) {
                        throw new IllegalArgumentException("내보내기 폴더가 분석 대상 저장소(" + r.name + ")와 같습니다. 다른 폴더를 고르세요");
                    }
                }
            }
            cfg.save(v);
            return "설정을 저장했습니다. 다시 켜지 않아도 바로 적용됩니다";
        });
    }

    @PostMapping("/backups")
    public String createBackup(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> "백업을 만들었습니다: " + backup.create().name());
    }

    @GetMapping("/backups/{name}")
    public org.springframework.http.ResponseEntity<org.springframework.core.io.Resource> downloadBackup(@PathVariable String name) {
        return backup.resolve(name)
                .map(p -> org.springframework.http.ResponseEntity.ok()
                        .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                        .body((org.springframework.core.io.Resource) new org.springframework.core.io.FileSystemResource(p)))
                .orElse(org.springframework.http.ResponseEntity.notFound().build());
    }

    @PostMapping("/analysis/reanalyze-old")
    public String reanalyzeOld(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> "예전 프롬프트로 분석된 커밋 " + commits.resetOldPrompt(Prompts.COMMIT_ANALYSIS.label())
                + "개를 다시 분석 대기로 돌렸습니다. 하루 자동 분석 한도 안에서 차례로 다시 분석합니다");
    }

    @PostMapping("/export/run")
    public String runExport(RedirectAttributes ra) {
        jobs.submit("career-log 내보내기", p -> {
            p.total(1);
            p.resultUrl("/settings");
            ExportLog l = export.export();
            p.step("완료");
            if ("FAILED".equals(l.status)) throw new IllegalStateException("내보내기 실패: " + l.message);
            return l.message;
        });
        ra.addFlashAttribute("ok", "백그라운드에서 내보내기를 시작했습니다");
        return "redirect:/settings";
    }

    @GetMapping("/export/preview")
    public String preview(Model m) {
        Map<String, String> files = export.preview();
        Map<String, String> html = new LinkedHashMap<>();
        files.forEach((k, v) -> html.put(k, md.html(v)));
        m.addAttribute("files", html);
        m.addAttribute("page", "settings");
        return "export-preview";
    }
}
