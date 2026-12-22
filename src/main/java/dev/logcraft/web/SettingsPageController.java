package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.service.AiAssistService;
import dev.logcraft.service.AutoStart;
import dev.logcraft.service.BackupService;
import dev.logcraft.service.DataFolderService;
import dev.logcraft.service.EnvironmentProbe;
import dev.logcraft.service.Prompts;
import dev.logcraft.service.SettingsService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * 설정 화면: 커밋 이메일, 정제 규칙, AI 연결, 동작 설정, 화면 테마.
 * 규칙과 검증은 SettingsService 에 있고, 여기서는 요청을 받아 결과 문구를 보여 준다.
 * (내보내기는 ExportPageController, 백업은 BackupController)
 */
@Controller
public class SettingsPageController {

    /** 화면에 보이는 엔진 이름 */
    static final Map<String, String> ENGINE_LABELS = Map.of(
            "claude-cli", "Claude Code", "codex-cli", "Codex", "anthropic", "Anthropic API",
            "ollama", "Ollama (내 PC 모델)", "mock", "mock (테스트용 가짜 응답)", "demo", "데모 엔진");

    private final SettingsService settings;
    private final AiAssistService assist;
    private final EnvironmentProbe probe;
    private final BackupService backup;
    private final RuntimeConfig cfg;
    private final DataFolderService dataFolder;
    private final AutoStart autoStart;

    public SettingsPageController(SettingsService settings, AiAssistService assist, EnvironmentProbe probe,
                                  BackupService backup, RuntimeConfig cfg, DataFolderService dataFolder, AutoStart autoStart) {
        this.autoStart = autoStart;
        this.settings = settings;
        this.assist = assist;
        this.probe = probe;
        this.backup = backup;
        this.cfg = cfg;
        this.dataFolder = dataFolder;
    }

    @GetMapping("/settings")
    public String settings(Model m) {
        SettingsService.View v = settings.view();
        m.addAttribute("emails", v.emails());
        m.addAttribute("rules", v.rules());
        m.addAttribute("ruleProblems", v.ruleProblems());
        m.addAttribute("exports", v.recentExports());
        m.addAttribute("engine", v.engine());
        m.addAttribute("claudeCommand", v.claudeCommand());
        m.addAttribute("claudeIsolated", v.claudeIsolated());
        m.addAttribute("oldPrompt", v.oldPromptCount());
        m.addAttribute("security", v.security());
        m.addAttribute("cfg", cfg);
        m.addAttribute("engines", cfg.engines());
        m.addAttribute("engineLabels", ENGINE_LABELS);
        m.addAttribute("probe", probe.report(false));
        m.addAttribute("backups", backup.list());
        m.addAttribute("backupDir", backup.directory().toString());
        m.addAttribute("dataHome", dataFolder.report().home().toString());
        m.addAttribute("dataDbDir", dataFolder.dbDir());
        m.addAttribute("dataLogFile", dataFolder.logFile());
        m.addAttribute("dataTokenFile", dataFolder.tokenFile());
        m.addAttribute("dataAccess", dataFolder.accessText());
        m.addAttribute("dataSync", dataFolder.report().sync());
        m.addAttribute("dataAccessState", dataFolder.accessState());
        m.addAttribute("autoStart", autoStart);
        m.addAttribute("prompts", Prompts.ALL);
        m.addAttribute("page", "settings");
        return "settings";
    }

    // ------------------------------------------------------------ 커밋 이메일
    @PostMapping("/settings/emails")
    public String addEmail(@RequestParam String email, @RequestParam(defaultValue = "/settings") String back,
                           RedirectAttributes ra) {
        return Flash.act(ra, Flash.localPath(back, "/settings"), () -> settings.addAuthorEmail(email)
                ? "추가했습니다. 이 이메일로 작성된 커밋을 백그라운드에서 다시 모읍니다"
                : "이미 등록한 이메일입니다");
    }

    @PostMapping("/settings/emails/delete")
    public String removeEmail(@RequestParam String email, @RequestParam(defaultValue = "/repos") String back,
                              RedirectAttributes ra) {
        return Flash.act(ra, Flash.localPath(back, "/repos"), () -> {
            settings.removeAuthorEmail(email);
            return "지웠습니다";
        });
    }

    // ------------------------------------------------------------ 정제 규칙
    @PostMapping("/settings/masks")
    public String addMask(@RequestParam String pattern, @RequestParam String replacement,
                          @RequestParam(defaultValue = "false") boolean isRegex, RedirectAttributes ra) {
        return Flash.act(ra, "/settings#masks", () -> {
            settings.addMaskRule(pattern, replacement, isRegex);
            return "정제 규칙을 추가했습니다";
        });
    }

    /** 기록에서 지울 만한 이름을 AI 가 찾아 후보로 보여 준다 (추가는 사용자가 골라서) */
    @PostMapping("/settings/masks/suggest")
    public String suggestMasks(RedirectAttributes ra) {
        return Flash.act(ra, "/settings#masks", () -> {
            List<AiAssistService.MaskSuggestion> l = assist.suggestMasks();
            ra.addFlashAttribute("maskSuggestions", l);
            return l.isEmpty() ? "새로 지울 만한 이름을 찾지 못했습니다" : "후보 " + l.size() + "개를 찾았습니다. 추가할 것을 고르세요";
        });
    }

    @PostMapping("/settings/masks/bulk")
    public String addMasks(@RequestParam Map<String, String> form, RedirectAttributes ra) {
        return Flash.act(ra, "/settings#masks", () -> "정제 규칙 " + settings.addPickedMaskRules(form) + "개를 추가했습니다");
    }

    @PostMapping("/settings/masks/{id}/delete")
    public String removeMask(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            settings.removeMaskRule(id);
            return "지웠습니다";
        });
    }

    // ------------------------------------------------------------ AI 연결
    @PostMapping("/settings/ai/detect")
    public String detect(RedirectAttributes ra) {
        return Flash.act(ra, "/settings#ai", () -> {
            EnvironmentProbe.Report r = probe.report(true);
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
            LlmRouter.Result r = settings.testConnection();
            return "LLM 응답: " + (r.text().length() > 100 ? r.text().substring(0, 100) : r.text()) + " (" + r.model() + ")";
        });
    }

    // ------------------------------------------------------------ PC 를 켤 때 자동 시작
    @PostMapping("/settings/autostart")
    public String autoStart(@RequestParam boolean on, @RequestParam(defaultValue = "/settings") String back, RedirectAttributes ra) {
        return Flash.act(ra, Flash.localPath(back, "/settings"), () -> {
            cfg.save(Map.of(RuntimeConfig.Keys.AUTOSTART_ASKED, "true"));   // 다시 묻지 않는다
            if (!on && !autoStart.enabled()) return "알겠습니다. 필요하면 설정 화면에서 켤 수 있습니다";
            autoStart.set(on);
            return on ? "이제 PC 에 로그인하면 logCraft 가 작은 창으로 켜집니다. 화면은 run.bat 이나 즐겨찾기로 여세요" : "자동 시작을 껐습니다";
        });
    }

    // ------------------------------------------------------------ 동작 설정·테마
    @PostMapping("/settings/runtime")
    public String saveRuntime(@RequestParam Map<String, String> form, RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> {
            settings.saveRuntime(form);
            return "설정을 저장했습니다. 다시 켜지 않아도 바로 적용됩니다";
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
        if ("fetch".equals(xrw)) return ResponseEntity.noContent().build();
        return "redirect:" + backFromReferer(referer);
    }

    /** Referer 의 이 서버 안 경로로 돌아간다. 다른 사이트·잘못된 값이면 홈으로 */
    static String backFromReferer(String referer) {
        if (referer == null) return "/";
        try {
            URI u = URI.create(referer);
            return Flash.localPath(u.getRawPath() + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery()), "/");
        } catch (IllegalArgumentException e) {
            return "/";
        }
    }
}
