package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.DocType;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.service.AiAssistService;
import dev.logcraft.service.DocumentService;
import dev.logcraft.service.DocumentTypes;
import dev.logcraft.service.JobService;
import dev.logcraft.support.UserMessages;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** 문서 화면: 만들기(백그라운드), 문서 종류, 보기·고치기, 다른 언어로 옮기기 */
@Controller
public class DocumentPageController {

    private final DocumentService documents;
    private final DocumentTypes types;
    private final AiAssistService assist;
    private final Markdown md;
    private final JobService jobs;
    private final RuntimeConfig cfg;

    public DocumentPageController(DocumentService documents, DocumentTypes types, AiAssistService assist, Markdown md,
                                  JobService jobs, RuntimeConfig cfg) {
        this.documents = documents;
        this.types = types;
        this.assist = assist;
        this.md = md;
        this.jobs = jobs;
        this.cfg = cfg;
    }

    @GetMapping("/documents")
    public String documents(@RequestParam(required = false) Integer page, Model m) {
        Page<Document> pg = Page.load(page, 20, documents.count(), documents::page);
        m.addAttribute("pg", pg);
        m.addAttribute("docs", pg.items());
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
        try {
            documents.requireLanguage(lang);
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("error", UserMessages.of(e));
            return "redirect:/documents";
        }
        String label = types.find(type).map(DocumentTypes.Kind::label).orElse(type);
        cfg.setDocLang(lang); // 다음에도 같은 언어를 기본으로
        jobs.submit("문서 만들기: " + label + ("ko".equals(lang) ? "" : " (" + Document.LANGUAGES.get(lang) + ")"), p -> {
            p.total(1);
            Document d = documents.generate(type, focus, from, to, confirmedOnly, highlightOnly, lang, p::note);
            p.resultUrl("/documents/" + d.id);
            p.step("완료");
            return "'" + d.title + "' 문서를 만들었습니다";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 문서를 쓰고 있어요 (1~2분 정도). 끝나면 화면 위쪽에 '결과 보기'가 나타납니다");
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
        Document d = documents.require(id);
        m.addAttribute("d", d);
        m.addAttribute("roleLabel", DocType.focusLabel(d.targetRole));
        m.addAttribute("languages", Document.LANGUAGES);
        List<WorkItem> sources = documents.sources(id);
        m.addAttribute("sources", sources);
        Map<Long, String> hints = sources.stream().collect(Collectors.toMap(w -> w.id, DocumentPageController::hint, (a, b) -> a));
        m.addAttribute("html", md.document(d.contentMd, hints::get));
        m.addAttribute("cov", documents.coverage(d));
        m.addAttribute("draftSources", sources.stream().filter(w -> !w.isConfirmed()).count());
        m.addAttribute("exportConfigured", cfg.exportConfigured());
        m.addAttribute("page", "docs");
        return "document";
    }

    /** 근거 번호에 올려 두면 보일 내용: 문장과 견줄 수 있게 무엇을 했고 어떻게 됐는지 */
    private static String hint(WorkItem w) {
        StringBuilder sb = new StringBuilder(w.title);
        if (w.solution != null) sb.append("\n한 일: ").append(w.solution);
        if (w.result != null) sb.append("\n결과: ").append(w.result);
        return sb.length() > 500 ? sb.substring(0, 500) + "…" : sb.toString();
    }

    @PostMapping("/documents/{id}")
    public String saveDocument(@PathVariable long id, @RequestParam String title, @RequestParam String contentMd,
                               RedirectAttributes ra) {
        return Flash.act(ra, "/documents/" + id, () -> {
            documents.save(id, title, contentMd);
            return "저장했습니다";
        });
    }

    /** 내보내기에 넣기·빼기. 바로 올리지는 않고 다음 내보내기 때 반영된다 */
    @PostMapping("/documents/{id}/exportable")
    public String setExportable(@PathVariable long id, @RequestParam boolean value, RedirectAttributes ra) {
        return Flash.act(ra, "/documents/" + id, () -> {
            int replaced = documents.setExportable(id, value);
            if (!value) return "내보내기에서 제외했습니다. 이미 올라간 파일은 다음 내보내기 때 지웁니다";
            return "내보내기에 포함했습니다. 다음 내보내기 때 정제해서 올립니다"
                    + (replaced > 0 ? " (같은 종류·기간의 예전 문서 대신 이 문서가 나갑니다)" : "");
        });
    }

    /** 이 문서를 다른 언어로 옮긴 새 문서 만들기 (백그라운드, 끝나면 '결과 보기'로 새 문서) */
    @PostMapping("/documents/{id}/translate")
    public String translate(@PathVariable long id, @RequestParam String lang, RedirectAttributes ra) {
        try {
            documents.checkTranslatable(id, lang);
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("error", UserMessages.of(e));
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
            documents.delete(id);
            return "문서를 지웠습니다";
        });
    }
}
