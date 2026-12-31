package dev.logcraft.web;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.Repo;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.service.JobService;
import dev.logcraft.service.RepoService;
import dev.logcraft.service.WorkItemService;
import dev.logcraft.support.UserMessages;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.*;

/** 작업 화면: 묶음 제안, 일괄 처리·합치기, 작업 상세·고치기, 보강 질문 */
@Controller
public class WorkItemPageController {

    private final WorkItemService workItems;
    private final RepoService repos;
    private final JobService jobs;
    private final RuntimeConfig cfg;

    public WorkItemPageController(WorkItemService workItems, RepoService repos, JobService jobs, RuntimeConfig cfg) {
        this.cfg = cfg;
        this.workItems = workItems;
        this.repos = repos;
        this.jobs = jobs;
    }

    @GetMapping("/work-items")
    public String workItems(@RequestParam(required = false) Long repoId, @RequestParam(required = false) String status,
                            @RequestParam(required = false) String q, @RequestParam(required = false) Integer page, Model m) {
        Page<WorkItem> result = Page.load(page, 20, workItems.count(repoId, status, q), (limit, offset) -> workItems.page(repoId, status, q, limit, offset));
        m.addAttribute("pg", result);
        m.addAttribute("items", result.items());
        m.addAttribute("openQuestions", workItems.openQuestions().size());
        m.addAttribute("repos", repos.list());
        m.addAttribute("repoId", repoId);
        m.addAttribute("status", Flash.nz(status));
        m.addAttribute("q", Flash.nz(q));
        m.addAttribute("autoGroup", cfg.autoGroup());
        m.addAttribute("page", "work");
        return "work-items";
    }

    @PostMapping("/work-items/suggest")
    public String suggest(@RequestParam(required = false) Long repoId, RedirectAttributes ra) {
        if (repoId == null) return suggestAll(ra);
        Repo r = repos.require(repoId);
        jobs.submit("작업 묶기: " + r.name, p -> {
            p.resultUrl("/work-items?repoId=" + repoId);
            List<Long> ids = workItems.suggest(repoId, true, p);
            return ids.isEmpty() ? "새로 묶을 커밋이 없습니다 (분석 완료된 커밋만 묶습니다)"
                    : "작업 " + ids.size() + "개를 정리했습니다. 확인 후 확정하세요";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 묶기를 시작했습니다. 화면 위쪽에서 진행 상황을 볼 수 있어요");
        return "redirect:" + Flash.keepView("/work-items");
    }

    private String suggestAll(RedirectAttributes ra) {
        jobs.submit("모든 저장소 작업 묶기", p -> {
            p.resultUrl("/work-items");
            int total = 0;
            // 저장소마다 따로 세는 진행률을 하나로 이어 붙인다
            int[] base = {0}, cur = {0};
            JobService.Progress acc = new JobService.Progress() {
                public void total(int t) { cur[0] = t; p.total(base[0] + t); }
                public void step(String m) { p.step(m); }
                public void note(String m) { p.note(m); }
                public void resultUrl(String u) { p.resultUrl(u); }
            };
            for (Repo r : repos.listActive()) {
                total += workItems.suggest(r.id, true, acc).size();
                base[0] += cur[0];
                cur[0] = 0;
            }
            return total == 0 ? "새로 묶을 커밋이 없습니다" : "작업 " + total + "개를 정리했습니다. 보강 질문에 답한 뒤 확정하세요";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 모든 저장소 묶기를 시작했습니다");
        return "redirect:" + Flash.keepView("/work-items");
    }

    @PostMapping("/work-items/bulk")
    public String bulk(@RequestParam String action, @RequestParam(name = "ids", required = false) List<Long> ids,
                       RedirectAttributes ra) {
        if (ids == null || ids.isEmpty()) {
            ra.addFlashAttribute("error", "작업을 하나 이상 고르세요");
            return "redirect:" + Flash.keepView("/work-items");
        }
        if ("summarize".equals(action)) {
            List<Long> targets = new ArrayList<>(ids);
            jobs.submit("작업 " + targets.size() + "개 다시 요약", p -> {
                p.total(targets.size());
                p.resultUrl("/work-items");
                for (Long id : targets) {
                    workItems.summarize(id);
                    p.step("W" + id + " 요약");
                }
                return "작업 " + targets.size() + "개를 다시 요약했습니다";
            });
            ra.addFlashAttribute("ok", "백그라운드에서 다시 요약을 시작했습니다");
            return "redirect:" + Flash.keepView("/work-items");
        }
        return Flash.act(ra, "/work-items", () -> "작업 " + workItems.bulk(action, ids) + "개를 바꿨습니다");
    }

    @PostMapping("/work-items/merge")
    public String merge(@RequestParam(name = "ids", required = false) List<Long> ids, RedirectAttributes ra) {
        if (ids == null || ids.size() < 2) {
            ra.addFlashAttribute("error", "합칠 작업을 두 개 이상 고르세요");
            return "redirect:" + Flash.keepView("/work-items");
        }
        long target;
        try {
            target = workItems.merge(ids);
        } catch (RuntimeException e) {
            ra.addFlashAttribute("error", UserMessages.of(e));
            return "redirect:" + Flash.keepView("/work-items");
        }
        ra.addFlashAttribute("ok", "작업을 합쳤습니다. 다시 요약을 눌러 내용을 갱신하세요");
        return "redirect:/work-items/" + target;
    }

    @GetMapping("/work-items/{id}")
    public String workItem(@PathVariable long id, Model m) {
        WorkItem w = workItems.require(id);
        workItems.opened(id);
        m.addAttribute("w", w);
        m.addAttribute("nextDraft", w.isConfirmed() ? null : workItems.nextDraft(id));
        m.addAttribute("commits", workItems.commitsOf(id));
        m.addAttribute("notes", workItems.notesOf(id));
        m.addAttribute("page", "work");
        return "work-item";
    }

    @PostMapping("/work-items/{id}")
    public String saveWorkItem(@PathVariable long id, @ModelAttribute WorkItemForm f, RedirectAttributes ra) {
        return Flash.act(ra, "/work-items/" + id, () -> {
            WorkItem w = new WorkItem();
            w.id = id;
            w.title = f.title;
            w.problem = f.problem;
            w.solution = f.solution;
            w.result = f.result;
            w.techStack = workItems.techCsvToJson(f.techStack);
            w.impact = f.impact;
            w.resumeCandidate = f.resumeCandidate;
            w.exportable = f.exportable;
            workItems.updateEditable(w);
            return "저장했습니다";
        });
    }

    @PostMapping("/work-items/{id}/summarize")
    public String summarize(@PathVariable long id, RedirectAttributes ra) {
        WorkItem w = workItems.find(id);
        jobs.submit("다시 요약: " + (w == null ? "W" + id : w.title), p -> {
            p.total(1);
            p.resultUrl("/work-items/" + id);
            workItems.summarize(id);
            p.step("완료");
            return "작업 요약을 다시 만들었습니다";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 다시 요약하고 있어요. 끝나면 화면 위쪽에 '결과 보기'가 나타납니다");
        return "redirect:/work-items/" + id;
    }

    @PostMapping("/work-items/{id}/confirm")
    public String confirm(@PathVariable long id, @RequestParam boolean value, @RequestParam(defaultValue = "false") boolean next, RedirectAttributes ra) {
        if (value && next) {
            // 초안이 여러 개일 때 목록을 오가지 않고 이어서 본다
            Long after = workItems.nextDraft(id);
            return Flash.act(ra, after == null ? "/work-items" : "/work-items/" + after, () -> {
                workItems.setConfirmed(id, true);
                return "W" + id + " 을(를) 확정했습니다. " + (after == null ? "확인할 초안을 모두 봤습니다" : "다음 초안입니다");
            });
        }
        return Flash.act(ra, "/work-items/" + id, () -> {
            workItems.setConfirmed(id, value);
            return value ? "확정했습니다" : "초안으로 되돌렸습니다";
        });
    }

    @PostMapping("/work-items/{id}/delete")
    public String deleteWorkItem(@PathVariable long id, RedirectAttributes ra) {
        return Flash.act(ra, "/work-items", () -> {
            workItems.delete(id);
            return "작업을 지웠습니다 (커밋은 다시 묶을 수 있게 남습니다)";
        });
    }

    @PostMapping("/work-items/{id}/detach")
    public String detach(@PathVariable long id, @RequestParam String hash, RedirectAttributes ra) {
        return Flash.act(ra, "/work-items/" + id, () -> {
            workItems.detachCommit(id, hash);
            return "커밋을 작업에서 뺐습니다";
        });
    }

    @PostMapping("/work-items/{id}/memo")
    public String memo(@PathVariable long id, @RequestParam String memo, RedirectAttributes ra) {
        return Flash.act(ra, "/work-items/" + id, () -> {
            workItems.addMemo(id, memo);
            return "메모를 남겼습니다. '다시 요약'을 누르면 반영됩니다";
        });
    }

    @PostMapping("/notes/{noteId}/answer")
    public String answer(@PathVariable long noteId, @RequestParam long workItemId, @RequestParam String answer,
                         RedirectAttributes ra) {
        return Flash.act(ra, "/work-items/" + workItemId, () -> {
            workItems.answer(noteId, answer);
            return "답을 저장했습니다. '다시 요약'을 누르면 반영됩니다";
        });
    }

    @PostMapping("/notes/{noteId}/delete")
    public String deleteNote(@PathVariable long noteId, @RequestParam long workItemId, RedirectAttributes ra) {
        return Flash.act(ra, "/work-items/" + workItemId, () -> {
            workItems.deleteNote(noteId);
            return null;
        });
    }

    @GetMapping("/questions")
    public String questions(@RequestParam(required = false) Integer page, Model m) {
        // 작업 하나의 질문이 쪽 사이에서 갈리지 않게 작업 수로 나눈다
        Page<Map.Entry<Long, List<WorkItemNote>>> pg = Page.load(page, 10, workItems.countItemsWithQuestions(),
                (limit, offset) -> List.copyOf(workItems.openQuestions(limit, offset).entrySet()));
        m.addAttribute("pg", pg);
        m.addAttribute("byItem", pg.items());
        m.addAttribute("count", workItems.openQuestions().size());
        m.addAttribute("page", "questions");
        return "questions";
    }

    /** @param skip '모름'으로 표시한 질문. rest 가 true 면 이 쪽에서 답하지 않은 질문을 모두 모름으로 */
    @PostMapping("/questions")
    public String answerAll(@RequestParam Map<String, String> form, @RequestParam(required = false) Set<Long> skip,
                            @RequestParam(defaultValue = "false") boolean rest,
                            @RequestParam(defaultValue = "false") boolean resummarize, RedirectAttributes ra) {
        Set<Long> touched = new LinkedHashSet<>();
        int answered = 0, dismissed = 0;
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (!e.getKey().startsWith("answer_") || e.getValue() == null) continue;
            String[] parts = e.getKey().split("_"); // answer_{noteId}_{workItemId}
            long note = Long.parseLong(parts[1]);
            if (e.getValue().isBlank()) {
                if (rest || skip != null && skip.contains(note)) dismissed += workItems.dismiss(note);
                continue;
            }
            workItems.answer(note, e.getValue());
            touched.add(Long.parseLong(parts[2]));
            answered++;
        }
        if (dismissed > 0 && answered == 0) {
            ra.addFlashAttribute("ok", "질문 " + dismissed + "개를 모름으로 끝냈습니다. 다시 묻지 않습니다");
            return "redirect:" + Flash.keepView("/questions");
        }
        if (answered == 0) {
            ra.addFlashAttribute("error", "답을 적거나 '모름'을 골라 주세요");
            return "redirect:" + Flash.keepView("/questions");
        }
        String msg = "답 " + answered + "개를 저장했습니다" + (dismissed > 0 ? ". 모름 " + dismissed + "개는 다시 묻지 않습니다" : "");
        if (resummarize) {
            List<Long> targets = new ArrayList<>(touched);
            jobs.submit("답을 반영해 작업 " + targets.size() + "개 다시 요약", p -> {
                p.total(targets.size());
                p.resultUrl("/work-items");
                for (Long id : targets) {
                    workItems.summarize(id);
                    p.step("W" + id + " 요약");
                }
                return "작업 " + targets.size() + "개에 답을 반영했습니다";
            });
            msg += ". 답한 작업 " + targets.size() + "개를 백그라운드에서 다시 요약합니다";
        }
        ra.addFlashAttribute("ok", msg);
        return "redirect:" + Flash.keepView("/questions");
    }

    public static class WorkItemForm {
        public String title;
        public String problem;
        public String solution;
        public String result;
        public String techStack;
        public String impact;
        public boolean resumeCandidate;
        public boolean exportable;

        public void setTitle(String v) { title = v; }
        public void setProblem(String v) { problem = v; }
        public void setSolution(String v) { solution = v; }
        public void setResult(String v) { result = v; }
        public void setTechStack(String v) { techStack = v; }
        public void setImpact(String v) { impact = v; }
        public void setResumeCandidate(boolean v) { resumeCandidate = v; }
        public void setExportable(boolean v) { exportable = v; }
    }
}
