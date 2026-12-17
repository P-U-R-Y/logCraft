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

/** AI 비서 화면 */
@Controller
public class AssistantPageController {

    private final RepoMapper repos;
    private final CommitMapper commits;
    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final SettingsMapper settings;
    private final AssistantService assistant;
    private final LlmRouter llm;
    private final Markdown md;
    private final UsageService usage;
    private final dev.logcraft.config.RuntimeConfig cfg;
    private final DocumentMapper docs;

    public AssistantPageController(DocumentMapper docs, dev.logcraft.config.RuntimeConfig cfg, RepoMapper repos, CommitMapper commits, WorkItemMapper items, NoteMapper notes, SettingsMapper settings, AssistantService assistant, LlmRouter llm, Markdown md, UsageService usage) {
        this.repos = repos;
        this.commits = commits;
        this.items = items;
        this.notes = notes;
        this.settings = settings;
        this.assistant = assistant;
        this.llm = llm;
        this.md = md;
        this.usage = usage;
        this.cfg = cfg;
        this.docs = docs;
    }

    @GetMapping("/")
    public String home(Model m) {
        List<AssistantMessage> history = assistant.history();
        history.forEach(x -> x.html = md.html(x.content));
        m.addAttribute("history", history);
        Map<String, Long> counts = new HashMap<>();
        for (Map<String, Object> row : commits.countByStatus()) {
            counts.put(String.valueOf(row.get("status")), ((Number) row.get("cnt")).longValue());
        }
        m.addAttribute("counts", counts);
        m.addAttribute("repoCount", repos.findAll().size());
        m.addAttribute("itemCount", items.count(null, null));
        m.addAttribute("emails", settings.authorEmails());
        m.addAttribute("engine", llm.describe());
        m.addAttribute("openQuestions", notes.findOpen().size());
        m.addAttribute("autoToday", usage.automaticCallsToday());
        m.addAttribute("autoLimit", usage.settings().dailyAutoLimit());
        m.addAttribute("autoBlocked", usage.automaticBlockedReason());
        m.addAttribute("manualPaused", usage.isManuallyPaused());
        m.addAttribute("quickPrompts", cfg.quickPrompts());
        m.addAttribute("llmOk", usage.hasSuccessfulCall());
        m.addAttribute("docCount", docs.count());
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
