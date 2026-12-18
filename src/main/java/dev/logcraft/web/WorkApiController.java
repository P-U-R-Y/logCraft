package dev.logcraft.web;

import dev.logcraft.domain.Status;
import dev.logcraft.domain.DocType;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.domain.WorkItemNote;
import dev.logcraft.service.AssistantService;
import dev.logcraft.service.DocumentService;
import dev.logcraft.service.WorkItemService;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** JSON API: 작업·보강 질문, 문서, AI 비서 (화면의 채팅창도 /assistant/ask 를 쓴다) */
@RestController
@RequestMapping("/api")
public class WorkApiController extends ApiSupport {

    private final WorkItemService workItems;
    private final DocumentService documents;
    private final AssistantService assistant;
    private final Markdown md;

    public WorkApiController(WorkItemService workItems, DocumentService documents, AssistantService assistant, Markdown md) {
        this.workItems = workItems;
        this.documents = documents;
        this.assistant = assistant;
        this.md = md;
    }

    @PostMapping("/work-items/suggest")
    public Map<String, Object> suggest(@RequestParam long repoId) {
        return Map.of("created", workItems.suggest(repoId, true));
    }

    /** 보내지 않은 칸은 그대로 둔다. status 를 보내면 확정·초안도 바꾼다 */
    @PutMapping("/work-items/{id}")
    public Map<String, Object> updateWorkItem(@PathVariable long id, @RequestBody WorkItem w) {
        w.id = id;
        workItems.updateEditable(w);
        if (w.status != null) workItems.setConfirmed(id, Status.Work.CONFIRMED.equals(w.status));
        return Map.of("ok", true);
    }

    @GetMapping("/work-items/{id}/questions")
    public List<WorkItemNote> questions(@PathVariable long id) {
        return workItems.notesOf(id);
    }

    @PostMapping("/work-items/{id}/questions")
    public Map<String, Object> answer(@PathVariable long id, @RequestBody Map<String, String> body) {
        workItems.answer(Long.parseLong(body.get("noteId")), body.get("answer"));
        return Map.of("ok", true);
    }

    @PostMapping("/documents")
    public Document generate(@RequestBody Map<String, String> body) {
        LocalDate from = body.get("from") == null ? null : LocalDate.parse(body.get("from"));
        LocalDate to = body.get("to") == null ? null : LocalDate.parse(body.get("to"));
        return documents.generate(body.getOrDefault("type", DocType.REPORT), body.getOrDefault("focus", ""),
                from, to, Boolean.parseBoolean(body.getOrDefault("confirmedOnly", "false")),
                Boolean.parseBoolean(body.getOrDefault("highlightOnly", "false")), body.getOrDefault("lang", "ko"));
    }

    @GetMapping("/documents/{id}")
    public Map<String, Object> document(@PathVariable long id) {
        return Map.of("document", documents.require(id), "sources", documents.sourceIds(id));
    }

    /** AI 비서 (화면의 채팅창이 쓴다) */
    @PostMapping("/assistant/ask")
    public Map<String, String> ask(@RequestBody Map<String, String> body) {
        String from = body.get("from"), to = body.get("to");
        String answer = assistant.ask(body.get("question"),
                from == null || from.isBlank() ? null : LocalDate.parse(from),
                to == null || to.isBlank() ? null : LocalDate.parse(to));
        return Map.of("answer", answer, "html", md.html(answer));
    }
}
