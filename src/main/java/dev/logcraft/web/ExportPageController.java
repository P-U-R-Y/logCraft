package dev.logcraft.web;

import dev.logcraft.domain.Status;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.ExportLog;
import dev.logcraft.service.ExportService;
import dev.logcraft.service.JobService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 내보내기 실행(백그라운드)과 미리보기 */
@Controller
public class ExportPageController {

    private final ExportService export;
    private final JobService jobs;
    private final Markdown md;
    private final RuntimeConfig cfg;

    public ExportPageController(ExportService export, JobService jobs, Markdown md, RuntimeConfig cfg) {
        this.export = export;
        this.jobs = jobs;
        this.md = md;
        this.cfg = cfg;
    }

    @PostMapping("/export/run")
    public String runExport(RedirectAttributes ra) {
        jobs.submit("내보내기", p -> {
            p.total(1);
            p.resultUrl("/settings");
            ExportLog l = export.export();
            p.step("완료");
            if (Status.Export.FAILED.equals(l.status)) throw new IllegalStateException("내보내기 실패: " + l.message);
            return l.message;
        });
        ra.addFlashAttribute("ok", "백그라운드에서 내보내기를 시작했습니다");
        return "redirect:/settings";
    }

    @GetMapping("/export/preview")
    public String preview(Model m) throws IOException {
        ExportService.ExportPreview p = export.previewSummary();
        Map<String, String> html = new LinkedHashMap<>();
        for (ExportService.PreviewFile f : p.files()) html.put(f.path(), md.html(f.content()));
        m.addAttribute("files", p.files());
        m.addAttribute("html", html);
        m.addAttribute("counts", p.counts());
        m.addAttribute("changes", p.changes());
        m.addAttribute("compared", p.compared());
        m.addAttribute("exportPath", cfg.exportPath());
        m.addAttribute("llmRewrite", cfg.exportLlmRewrite());
        m.addAttribute("page", "settings");
        return "export-preview";
    }
}
