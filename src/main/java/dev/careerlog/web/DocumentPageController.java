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

/** 문서 생성·편집 */
@Controller
public class DocumentPageController {

    private final WorkItemMapper items;
    private final DocumentMapper docs;
    private final DocumentService documents;
    private final Markdown md;
    private final JobService jobs;
    private final dev.careerlog.config.RuntimeConfig cfg;

    public DocumentPageController(WorkItemMapper items, DocumentMapper docs, DocumentService documents, Markdown md, JobService jobs, dev.careerlog.config.RuntimeConfig cfg) {
        this.items = items;
        this.docs = docs;
        this.documents = documents;
        this.md = md;
        this.jobs = jobs;
        this.cfg = cfg;
    }

    @GetMapping("/documents")
    public String documents(Model m) {
        m.addAttribute("docs", docs.findAll());
        m.addAttribute("types", DocType.LABELS);
        m.addAttribute("roles", cfg.roles());
        LocalDate today = LocalDate.now();
        LocalDate halfStart = today.getMonthValue() <= 6 ? today.withDayOfYear(1) : LocalDate.of(today.getYear(), 7, 1);
        m.addAttribute("defaultFrom", halfStart);
        m.addAttribute("defaultTo", today);
        m.addAttribute("page", "docs");
        return "documents";
    }

    @PostMapping("/documents")
    public String generate(@RequestParam String type, @RequestParam String role,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                           @RequestParam(defaultValue = "false") boolean confirmedOnly,
                           @RequestParam(defaultValue = "false") boolean resumeOnly,
                           RedirectAttributes ra) {
        jobs.submit("문서 만들기: " + DocType.label(type), p -> {
            p.total(1);
            Document d = documents.generate(type, role, from, to, confirmedOnly, resumeOnly);
            p.resultUrl("/documents/" + d.id);
            p.step("완료");
            return "'" + d.title + "' 문서를 만들었습니다";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 문서를 쓰고 있어요 (1분 정도). 끝나면 화면 위쪽에 '결과 보기'가 나타납니다");
        return "redirect:/documents";
    }

    @GetMapping("/documents/{id}")
    public String document(@PathVariable long id, Model m) {
        Document d = docs.find(id);
        if (d == null) return "redirect:/documents";
        m.addAttribute("d", d);
        m.addAttribute("html", md.html(d.contentMd));
        m.addAttribute("roleLabel", DocType.roleLabel(d.targetRole));
        List<WorkItem> sources = new ArrayList<>();
        for (Long wid : docs.sourceIds(id)) {
            WorkItem w = items.find(wid);
            if (w != null) sources.add(w);
        }
        m.addAttribute("sources", sources);
        m.addAttribute("page", "docs");
        return "document";
    }

    @PostMapping("/documents/{id}")
    public String saveDocument(@PathVariable long id, @RequestParam String title, @RequestParam String contentMd,
                               RedirectAttributes ra) {
        return Flash.act(ra, "/documents/" + id, () -> {
            Document d = docs.find(id);
            d.title = title;
            d.contentMd = contentMd;
            docs.update(d);
            return "저장했습니다";
        });
    }

    @PostMapping("/documents/{id}/delete")
    public String deleteDocument(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/documents", () -> {
            docs.delete(id);
            return "문서를 지웠습니다";
        });
    }
}
