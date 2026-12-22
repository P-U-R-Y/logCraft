package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.AssistantMessage;
import dev.logcraft.service.AssistantService;
import dev.logcraft.service.AutoStart;
import dev.logcraft.service.NoticeService;
import dev.logcraft.service.SettingsService;
import dev.logcraft.service.StatusService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.List;

/** 홈: AI 비서 대화와 '지금 상태' */
@Controller
public class AssistantPageController {

    private final AssistantService assistant;
    private final StatusService status;
    private final NoticeService notices;
    private final AutoStart autoStart;
    private final SettingsService settings;
    private final Markdown md;
    private final RuntimeConfig cfg;

    public AssistantPageController(AssistantService assistant, StatusService status, NoticeService notices, AutoStart autoStart, SettingsService settings,
                                   Markdown md, RuntimeConfig cfg) {
        this.assistant = assistant;
        this.status = status;
        this.notices = notices;
        this.autoStart = autoStart;
        this.settings = settings;
        this.md = md;
        this.cfg = cfg;
    }

    @GetMapping("/")
    public String home(Model m) {
        List<AssistantMessage> history = assistant.history();
        history.forEach(x -> x.html = md.html(x.content));
        m.addAttribute("history", history);
        StatusService.Snapshot s = status.snapshot();
        m.addAttribute("counts", s.commitCounts());
        m.addAttribute("repoCount", s.repoCount());
        m.addAttribute("itemCount", s.items());
        m.addAttribute("openQuestions", s.openQuestions());
        m.addAttribute("autoToday", s.autoToday());
        m.addAttribute("autoLimit", s.autoLimit());
        m.addAttribute("auto", status.autoState(s));
        m.addAttribute("notices", notices.current());
        m.addAttribute("ready", s.repoCount() > 0 && s.llmOk() && s.count("DONE") > 0);
        m.addAttribute("drafts", status.draftItems());
        m.addAttribute("autoGroup", cfg.autoGroup());
        m.addAttribute("offerAutoStart", autoStart.available() && !autoStart.enabled() && !cfg.autostartAsked());
        m.addAttribute("manualPaused", s.paused());
        m.addAttribute("llmOk", s.llmOk());
        m.addAttribute("docCount", s.docCount());
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("engine", settings.engineDescription());
        m.addAttribute("quickPrompts", cfg.quickPrompts());
        m.addAttribute("page", "home");
        return "assistant";
    }

    @PostMapping("/assistant/ask")
    public String ask(@RequestParam String question,
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                      RedirectAttributes ra) {
        return Flash.act(ra, "/", () -> {
            assistant.ask(question, from, to);
            return null;
        });
    }

    @PostMapping("/assistant/clear")
    public String clear(RedirectAttributes ra) {
        return Flash.act(ra, "/", () -> {
            assistant.clear();
            return "대화를 지웠습니다";
        });
    }
}
