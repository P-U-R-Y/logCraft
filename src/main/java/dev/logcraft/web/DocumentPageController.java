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

/** 문서 생성·편집 */
@Controller
public class DocumentPageController {

    private final dev.logcraft.service.AiAssistService assist;
    private final dev.logcraft.service.DocumentTypes types;
    private final WorkItemMapper items;
    private final DocumentMapper docs;
    private final DocumentService documents;
    private final Markdown md;
    private final JobService jobs;
    private final dev.logcraft.config.RuntimeConfig cfg;

    public DocumentPageController(dev.logcraft.service.AiAssistService assist, dev.logcraft.service.DocumentTypes types, WorkItemMapper items, DocumentMapper docs, DocumentService documents, Markdown md, JobService jobs, dev.logcraft.config.RuntimeConfig cfg) {
        this.assist = assist;
        this.types = types;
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
        m.addAttribute("types", types.list());
        m.addAttribute("focusPresets", cfg.focusPresets());
        m.addAttribute("languages", Document.LANGUAGES);
        m.addAttribute("defaultLang", Document.normalizeLang(cfg.docLang()));
        LocalDate today = LocalDate.now();
        m.addAttribute("defaultFrom", today.minusMonths(1).plusDays(1)); // 기본은 최근 한 달
        m.addAttribute("defaultTo", today);
        m.addAttribute("page", "docs");
        return "documents";
    }

    @PostMapping("/documents")
    public String generate(@RequestParam String type, @RequestParam(defaultValue = "") String focus,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                           @RequestParam(defaultValue = "false") boolean confirmedOnly,
                           @RequestParam(defaultValue = "false") boolean highlightOnly,
                           @RequestParam(defaultValue = "ko") String lang,
                           RedirectAttributes ra) {
        if (!Document.LANGUAGES.containsKey(lang)) {
            ra.addFlashAttribute("error", "지원하지 않는 언어입니다: " + lang);
            return "redirect:/documents";
        }
        String label = types.find(type).map(dev.logcraft.service.DocumentTypes.Kind::label).orElse(type);
        cfg.setDocLang(lang); // 다음에도 같은 언어를 기본으로
        jobs.submit("문서 만들기: " + label + ("ko".equals(lang) ? "" : " (" + Document.LANGUAGES.get(lang) + ")"), p -> {
            p.total(1);
            Document d = documents.generate(type, focus, from, to, confirmedOnly, highlightOnly, lang);
            p.resultUrl("/documents/" + d.id);
            p.step("완료");
            return "'" + d.title + "' 문서를 만들었습니다";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 문서를 쓰고 있어요 (1분 정도). 끝나면 화면 위쪽에 '결과 보기'가 나타납니다");
        return "redirect:/documents";
    }

    /** 한두 줄 설명 → AI 가 만든 초안을 '문서 종류 추가' 칸에 채워 보여 준다 (저장은 사용자가) */
    @PostMapping("/documents/templates/draft")
    public String draftTemplate(@RequestParam String description, RedirectAttributes ra) {
        ra.addFlashAttribute("draftDescription", description);
        return Flash.act(ra, "/documents#template", () -> {
            ra.addFlashAttribute("draft", assist.draftTemplate(description));
            return "AI 초안을 채웠습니다. 확인하고 고친 뒤 '추가'를 누르세요";
        });
    }

    @PostMapping("/documents/templates")
    public String addTemplate(@RequestParam String name, @RequestParam String instruction,
                              @RequestParam(defaultValue = "false") boolean external, RedirectAttributes ra) {
        return Flash.act(ra, "/documents", () -> "문서 종류 '" + types.save(name, instruction, external).name + "' 을(를) 추가했습니다");
    }

    @PostMapping("/documents/templates/{id}/delete")
    public String deleteTemplate(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/documents", () -> {
            types.delete(id);
            return "문서 종류를 지웠습니다 (이미 만든 문서는 남습니다)";
        });
    }

    @GetMapping("/documents/{id}")
    public String document(@PathVariable long id, Model m) {
        Document d = dev.logcraft.support.NotFoundException.require(docs.find(id), "문서");
        m.addAttribute("d", d);
        m.addAttribute("html", md.html(d.contentMd));
        m.addAttribute("roleLabel", DocType.focusLabel(d.targetRole));
        m.addAttribute("languages", Document.LANGUAGES);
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
            Document d = dev.logcraft.support.NotFoundException.require(docs.find(id), "문서");
            if (title == null || title.isBlank()) throw new IllegalArgumentException("제목을 적어 주세요");
            if (title.length() > 300) throw new IllegalArgumentException("제목은 300자 안으로 적어 주세요");
            if (contentMd != null && contentMd.length() > 200_000) throw new IllegalArgumentException("문서가 너무 깁니다 (20만 자 이하)");
            d.title = title.strip();
            d.contentMd = contentMd;
            docs.update(d);
            return "저장했습니다";
        });
    }

    /** 이 문서를 다른 언어로 옮긴 새 문서 만들기 (백그라운드, 끝나면 '결과 보기'로 새 문서) */
    @PostMapping("/documents/{id}/translate")
    public String translate(@PathVariable long id, @RequestParam String lang, RedirectAttributes ra) {
        Document src = dev.logcraft.support.NotFoundException.require(docs.find(id), "문서");
        if (!Document.LANGUAGES.containsKey(lang) || lang.equals(Document.normalizeLang(src.lang))) {
            ra.addFlashAttribute("error", "옮길 언어를 다시 골라 주세요");
            return "redirect:/documents/" + id;
        }
        jobs.submit("문서 번역: " + Document.LANGUAGES.get(lang), p -> {
            p.total(1);
            Document d = documents.translate(id, lang);
            p.resultUrl("/documents/" + d.id);
            p.step("완료");
            return "'" + d.title + "' 문서를 만들었습니다";
        });
        ra.addFlashAttribute("ok", Document.LANGUAGES.get(lang) + " 문서를 만들고 있어요. 원본은 그대로 두고 새 문서로 생깁니다");
        return "redirect:/documents/" + id;
    }

    @PostMapping("/documents/{id}/delete")
    public String deleteDocument(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/documents", () -> {
            docs.delete(id);
            return "문서를 지웠습니다";
        });
    }
}
