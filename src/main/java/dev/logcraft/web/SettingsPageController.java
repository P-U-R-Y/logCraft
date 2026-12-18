package dev.logcraft.web;

import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.*;
import dev.logcraft.llm.ClaudeCliEngine;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.*;
import dev.logcraft.service.*;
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

    private final dev.logcraft.service.AiAssistService assist;
    private final dev.logcraft.service.EnvironmentProbe probe;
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
    private final dev.logcraft.config.RuntimeConfig cfg;
    private final BackupService backup;

    public SettingsPageController(dev.logcraft.service.AiAssistService assist, dev.logcraft.service.EnvironmentProbe probe, RepoMapper repos, CommitMapper commits, SettingsMapper settings, ScanService scanService, ExportService export, LlmRouter llm, Markdown md, ClaudeCliEngine claudeCli, SetupService setup, JobService jobs, dev.logcraft.config.RuntimeConfig cfg, BackupService backup) {
        this.assist = assist;
        this.probe = probe;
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
        m.addAttribute("rules", settings.maskRules());
        m.addAttribute("exports", settings.recentExports());
        m.addAttribute("engine", llm.describe());
        m.addAttribute("claudeCommand", claudeCli.describeCommand());
        m.addAttribute("cfg", cfg);
        m.addAttribute("engines", cfg.engines());
        m.addAttribute("engineLabels", ENGINE_LABELS);
        m.addAttribute("probe", probe.report(false));
        m.addAttribute("claudeIsolated", claudeCli.isolated());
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
            String e = email == null ? "" : email.trim().toLowerCase(java.util.Locale.ROOT);
            if (!e.matches("[^\\s@]{1,64}@[^\\s@]{1,190}\\.[^\\s@]{1,63}")) throw new IllegalArgumentException("이메일 형식이 아닙니다: " + email);
            if (settings.authorEmails().contains(e)) return "이미 등록한 이메일입니다";
            settings.addAuthorEmail(e);
            for (Repo x : repos.findActive()) scanService.scanAndAnalyzeAsync(x.id);
            return "추가했습니다. 이 이메일로 작성된 커밋을 백그라운드에서 다시 모읍니다";
        });
    }

    @PostMapping("/settings/emails/delete")
    public String removeEmail(@RequestParam String email, @RequestParam(defaultValue = "/repos") String back,
                              RedirectAttributes ra) {
        return Flash.act(ra, Flash.localPath(back, "/repos"), () -> {
            settings.removeAuthorEmail(email);
            return "지웠습니다";
        });
    }

    @PostMapping("/settings/masks")
    public String addMask(@RequestParam String pattern, @RequestParam String replacement,
                          @RequestParam(defaultValue = "false") boolean isRegex, RedirectAttributes ra) {
        return Flash.act(ra, "/settings#masks", () -> {
            addRule(pattern, replacement, isRegex);
            return "정제 규칙을 추가했습니다";
        });
    }

    /** 기록에서 지울 만한 이름을 AI 가 찾아 후보로 보여 준다 (추가는 사용자가 골라서) */
    @PostMapping("/settings/masks/suggest")
    public String suggestMasks(RedirectAttributes ra) {
        return Flash.act(ra, "/settings#masks", () -> {
            List<dev.logcraft.service.AiAssistService.MaskSuggestion> l = assist.suggestMasks();
            ra.addFlashAttribute("maskSuggestions", l);
            return l.isEmpty() ? "새로 지울 만한 이름을 찾지 못했습니다" : "후보 " + l.size() + "개를 찾았습니다. 추가할 것을 고르세요";
        });
    }

    @PostMapping("/settings/masks/bulk")
    public String addMasks(@RequestParam Map<String, String> form, RedirectAttributes ra) {
        return Flash.act(ra, "/settings#masks", () -> {
            int added = 0;
            for (String k : form.keySet()) {
                if (!k.startsWith("pick_")) continue;
                String i = k.substring(5);
                addRule(form.get("term_" + i), form.get("replacement_" + i), false);
                added++;
            }
            if (added == 0) throw new IllegalArgumentException("추가할 후보를 하나 이상 고르세요");
            return "정제 규칙 " + added + "개를 추가했습니다";
        });
    }

    private void addRule(String pattern, String replacement, boolean isRegex) {
        if (pattern == null || pattern.isBlank()) throw new IllegalArgumentException("찾을 말을 적어 주세요");
        if (pattern.length() > 200 || (replacement != null && replacement.length() > 200)) {
            throw new IllegalArgumentException("찾을 말과 바꿀 말은 200자 안으로 적어 주세요");
        }
        if (isRegex) {
            try {
                java.util.regex.Pattern.compile(pattern);
            } catch (java.util.regex.PatternSyntaxException e) {
                throw new IllegalArgumentException("정규식이 올바르지 않습니다: " + e.getDescription());
            }
        }
        MaskRule r = new MaskRule();
        r.pattern = pattern.strip();
        r.replacement = replacement == null ? "" : replacement.strip();
        r.isRegex = isRegex;
        settings.addMaskRule(r);
    }

    @PostMapping("/settings/masks/{id}/delete")
    public String removeMask(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            settings.removeMaskRule(id);
            return "지웠습니다";
        });
    }

    /** 화면에 보이는 엔진 이름 */
    static final java.util.Map<String, String> ENGINE_LABELS = java.util.Map.of(
            "claude-cli", "Claude Code", "codex-cli", "Codex", "anthropic", "Anthropic API",
            "ollama", "Ollama (내 PC 모델)", "mock", "mock (테스트용 가짜 응답)", "demo", "데모 엔진");

    @PostMapping("/settings/ai/detect")
    public String detect(RedirectAttributes ra) {
        return Flash.act(ra, "/settings#ai", () -> {
            dev.logcraft.service.EnvironmentProbe.Report r = probe.report(true);
            return r.recommended() == null ? "쓸 수 있는 AI 도구를 찾지 못했습니다. 안내를 확인하세요"
                    : "다시 확인했습니다. 추천: " + r.recommendedLabel();
        });
    }

    @PostMapping("/settings/ai/apply")
    public String applyRecommendation(@RequestParam(defaultValue = "false") boolean localOnly, RedirectAttributes ra) {
        return Flash.act(ra, "/settings#ai", () -> probe.apply(probe.report(false), localOnly)
                + ". '연결 테스트'로 응답을 확인해 보세요");
    }

    @PostMapping("/settings/llm-test")
    public String llmTest(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            LlmRouter.Result r = llm.complete(LlmTask.PING, "OK 라고만 답하세요.", "연결 테스트");
            return "LLM 응답: " + (r.text().length() > 100 ? r.text().substring(0, 100) : r.text()) + " (" + r.model() + ")";
        });
    }

    /**
     * 화면 테마 바꾸기 (위쪽 메뉴의 테마 버튼). 화면 스크립트는 fetch 로 불러 새로고침 없이 바꾸고(204),
     * 스크립트가 없으면 보던 화면으로 돌아간다.
     */
    @PostMapping("/settings/theme")
    public Object theme(@RequestParam String theme, @RequestHeader(value = "X-Requested-With", required = false) String xrw,
                        @RequestHeader(value = "Referer", required = false) String referer) {
        cfg.setTheme(theme);
        if ("fetch".equals(xrw)) return org.springframework.http.ResponseEntity.noContent().build();
        String back = "/";
        if (referer != null) {
            try {
                java.net.URI u = java.net.URI.create(referer);
                back = Flash.localPath(u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery()), "/");
            } catch (IllegalArgumentException ignore) {
                // 잘못된 Referer 는 무시하고 홈으로
            }
        }
        return "redirect:" + back;
    }

    @PostMapping("/settings/runtime")
    public String saveRuntime(@RequestParam Map<String, String> form, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            Map<String, String> v = new LinkedHashMap<>();
            for (String k : List.of("commit-engine", "writer-engine", "claude-path", "claude-model", "claude-commit-model",
                    "anthropic-model", "anthropic-commit-model", "codex-path", "codex-model", "ollama-base-url", "ollama-model", "batch-size",
                    "export-path", "export-time", "roles", "quick-prompts")) {
                if (form.containsKey(k)) v.put(k, form.get(k));
            }
            // 체크박스는 체크하지 않으면 값이 오지 않는다
            v.put("export-enabled", String.valueOf(form.containsKey("export-enabled")));
            v.put("export-push", String.valueOf(form.containsKey("export-push")));
            v.put("export-llm-rewrite", String.valueOf(form.containsKey("export-llm-rewrite")));
            for (String e : List.of("commit-engine", "writer-engine")) {
                if (v.get(e) != null && !cfg.engines().contains(v.get(e))) {
                    throw new IllegalArgumentException("알 수 없는 엔진: " + v.get(e));
                }
            }
            dev.logcraft.config.RuntimeConfig.validateClaudePath(v.get("claude-path"));
            dev.logcraft.config.RuntimeConfig.validateToolPath(v.get("codex-path"), "codex");
            String t = v.getOrDefault("export-time", "");
            if (!t.isBlank() && !t.matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException("내보내기 시각은 23:00 처럼 적어 주세요");
            String bs = v.getOrDefault("batch-size", "");
            if (!bs.isBlank() && !bs.matches("\\d{1,2}")) throw new IllegalArgumentException("한 번에 분석할 커밋 수는 1~50 사이 숫자로 적어 주세요");
            String path = v.getOrDefault("export-path", "");
            if (!path.isBlank()) {
                java.nio.file.Path dir = dev.logcraft.llm.CliProcess.toPath(path);
                if (dir == null || !java.nio.file.Files.isDirectory(dir)) {
                    throw new IllegalArgumentException("내보내기 폴더가 없습니다: " + path + " (먼저 git clone 한 뒤 그 폴더를 적어 주세요)");
                }
                if (!java.nio.file.Files.exists(dir.resolve(".git"))) {
                    throw new IllegalArgumentException("git 저장소가 아닙니다: " + path + " (git clone 으로 받은 폴더를 적어 주세요)");
                }
                String norm = dev.logcraft.git.PathNormalizer.normalize(path);
                for (Repo r : repos.findAll()) {
                    if (norm.equals(dev.logcraft.git.PathNormalizer.normalize(r.localPath))) {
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
        jobs.submit("내보내기", p -> {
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
    public String preview(Model m) throws java.io.IOException {
        var files = export.previewChanges();
        Map<String, String> html = new LinkedHashMap<>();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (var f : files) {
            html.put(f.path(), md.html(f.content()));
            counts.merge(f.status().name(), 1L, Long::sum);
        }
        long changes = counts.getOrDefault("NEW", 0L) + counts.getOrDefault("CHANGED", 0L) + counts.getOrDefault("DELETE", 0L);
        m.addAttribute("files", files);
        m.addAttribute("html", html);
        m.addAttribute("counts", counts);
        m.addAttribute("changes", changes);
        m.addAttribute("compared", !counts.containsKey("UNKNOWN"));
        m.addAttribute("exportPath", cfg.exportPath());
        m.addAttribute("llmRewrite", cfg.exportLlmRewrite());
        m.addAttribute("page", "settings");
        return "export-preview";
    }
}
