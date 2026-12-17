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

/** 작업 묶기·편집과 보강 질문 */
@Controller
public class WorkItemPageController {

    private final RepoMapper repos;
    private final CommitMapper commits;
    private final WorkItemMapper items;
    private final NoteMapper notes;
    private final WorkItemService workItems;
    private final JobService jobs;

    public WorkItemPageController(RepoMapper repos, CommitMapper commits, WorkItemMapper items, NoteMapper notes, WorkItemService workItems, JobService jobs) {
        this.repos = repos;
        this.commits = commits;
        this.items = items;
        this.notes = notes;
        this.workItems = workItems;
        this.jobs = jobs;
    }

    @GetMapping("/work-items")
    public String workItems(@RequestParam(required = false) Long repoId, @RequestParam(required = false) String status,
                            @RequestParam(required = false) Integer page, Model m) {
        int pg = Page.clamp(page), size = 20;
        Page<WorkItem> result = new Page<>(items.listPage(repoId, status, size, Page.offset(pg, size)), pg, size,
                items.count(repoId, status));
        m.addAttribute("pg", result);
        m.addAttribute("items", result.items());
        m.addAttribute("openQuestions", notes.findOpen().size());
        m.addAttribute("repos", repos.findAll());
        m.addAttribute("repoId", repoId);
        m.addAttribute("status", Flash.nz(status));
        m.addAttribute("page", "work");
        return "work-items";
    }

    @PostMapping("/work-items/suggest")
    public String suggest(@RequestParam long repoId, RedirectAttributes ra) {
        Repo r = dev.logcraft.support.NotFoundException.require(repos.find(repoId), "저장소");
        jobs.submit("작업 묶기: " + r.name, p -> {
            p.resultUrl("/work-items?repoId=" + repoId);
            List<Long> ids = workItems.suggest(repoId, true, p);
            return ids.isEmpty() ? "새로 묶을 커밋이 없습니다 (분석 완료된 커밋만 묶습니다)"
                    : "작업 " + ids.size() + "개를 만들었습니다. 확인 후 확정하세요";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 묶기를 시작했습니다. 화면 위쪽에서 진행 상황을 볼 수 있어요");
        return "redirect:/work-items";
    }

    @PostMapping("/work-items/suggest-all")
    public String suggestAll(RedirectAttributes ra) {
        jobs.submit("모든 저장소 작업 묶기", p -> {
            p.resultUrl("/work-items");
            int total = 0;
            // 저장소마다 따로 세는 진행률을 하나로 이어 붙인다
            int[] base = {0}, cur = {0};
            JobService.Progress acc = new JobService.Progress() {
                public void total(int t) { cur[0] = t; p.total(base[0] + t); }
                public void step(String m) { p.step(m); }
                public void resultUrl(String u) { p.resultUrl(u); }
            };
            for (Repo r : repos.findActive()) {
                total += workItems.suggest(r.id, true, acc).size();
                base[0] += cur[0];
                cur[0] = 0;
            }
            return total == 0 ? "새로 묶을 커밋이 없습니다" : "작업 " + total + "개를 만들었습니다. 보강 질문에 답한 뒤 확정하세요";
        });
        ra.addFlashAttribute("ok", "백그라운드에서 모든 저장소 묶기를 시작했습니다");
        return "redirect:/work-items";
    }

    @PostMapping("/work-items/bulk")
    public String bulk(@RequestParam String action, @RequestParam(name = "ids", required = false) List<Long> ids,
                       RedirectAttributes ra) {
        if (ids == null || ids.isEmpty()) {
            ra.addFlashAttribute("error", "작업을 하나 이상 고르세요");
            return "redirect:/work-items";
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
            return "redirect:/work-items";
        }
        return Flash.act(ra, "/work-items", () -> "작업 " + workItems.bulk(action, ids) + "개를 바꿨습니다");
    }

    @PostMapping("/work-items/merge")
    public String merge(@RequestParam(name = "ids", required = false) List<Long> ids, RedirectAttributes ra) {
        if (ids == null || ids.size() < 2) {
            ra.addFlashAttribute("error", "합칠 작업을 두 개 이상 고르세요");
            return "redirect:/work-items";
        }
        long target = ids.get(0);
        return Flash.act(ra, "/work-items/" + target, () -> {
            workItems.merge(target, ids.subList(1, ids.size()));
            return "작업을 합쳤습니다. 다시 요약을 눌러 내용을 갱신하세요";
        });
    }

    @GetMapping("/work-items/{id}")
    public String workItem(@PathVariable long id, Model m) {
        WorkItem w = dev.logcraft.support.NotFoundException.require(items.find(id), "작업 W" + id);
        m.addAttribute("w", w);
        m.addAttribute("commits", commits.findByWorkItem(id));
        m.addAttribute("notes", notes.findByWorkItem(id));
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
        WorkItem w = items.find(id);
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
    public String confirm(@PathVariable long id, @RequestParam boolean value, RedirectAttributes ra) {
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
    public String questions(Model m) {
        List<WorkItemNote> open = notes.findOpen();
        Map<Long, List<WorkItemNote>> byItem = new LinkedHashMap<>();
        for (WorkItemNote n : open) byItem.computeIfAbsent(n.workItemId, k -> new ArrayList<>()).add(n);
        m.addAttribute("byItem", byItem);
        m.addAttribute("count", open.size());
        m.addAttribute("page", "questions");
        return "questions";
    }

    @PostMapping("/questions")
    public String answerAll(@RequestParam Map<String, String> form,
                            @RequestParam(defaultValue = "false") boolean resummarize, RedirectAttributes ra) {
        Set<Long> touched = new LinkedHashSet<>();
        int answered = 0;
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (!e.getKey().startsWith("answer_") || e.getValue() == null || e.getValue().isBlank()) continue;
            String[] parts = e.getKey().split("_"); // answer_{noteId}_{workItemId}
            workItems.answer(Long.parseLong(parts[1]), e.getValue());
            touched.add(Long.parseLong(parts[2]));
            answered++;
        }
        if (answered == 0) {
            ra.addFlashAttribute("error", "답을 하나도 적지 않았습니다");
            return "redirect:/questions";
        }
        String msg = "답 " + answered + "개를 저장했습니다";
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
        return "redirect:/questions";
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
