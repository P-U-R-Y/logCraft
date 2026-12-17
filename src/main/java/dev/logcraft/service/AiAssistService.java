package dev.logcraft.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Document;
import dev.logcraft.domain.MaskRule;
import dev.logcraft.domain.Repo;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.llm.JsonExtractor;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.*;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 사람이 하나하나 찾아 적던 설정을 AI 가 초안으로 만들어 준다. 결과는 항상 사용자가 확인하고 고친 뒤 저장한다.
 */
@Service
public class AiAssistService {

    public record TemplateDraft(String name, String instruction, boolean external) {}

    public record MaskSuggestion(String term, String replacement, String reason) {}

    private static final int MAX_TERMS = 15;

    private final LlmRouter llm;
    private final ObjectMapper om;
    private final RepoMapper repos;
    private final CommitMapper commits;
    private final WorkItemMapper items;
    private final DocumentMapper docs;
    private final SettingsMapper settings;

    public AiAssistService(LlmRouter llm, ObjectMapper om, RepoMapper repos, CommitMapper commits, WorkItemMapper items,
                           DocumentMapper docs, SettingsMapper settings) {
        this.llm = llm;
        this.om = om;
        this.repos = repos;
        this.commits = commits;
        this.items = items;
        this.docs = docs;
        this.settings = settings;
    }

    /** "슬랙에 붙일 짧은 주간 보고" 같은 설명 → 문서 종류 초안 */
    public TemplateDraft draftTemplate(String description) {
        if (description == null || description.isBlank()) throw new IllegalArgumentException("어떤 문서가 필요한지 한두 줄로 적어 주세요");
        String d = description.strip();
        if (d.length() > 500) throw new IllegalArgumentException("설명은 500자 안으로 적어 주세요");
        JsonNode j = JsonExtractor.extract(om, llm.complete(LlmTask.SUGGEST, Prompts.SUGGEST_DOC_TEMPLATE.text(), "# 설명\n" + d).text());
        String name = clip(JsonExtractor.textOrNull(j, "name"), 100);
        String instruction = clip(JsonExtractor.textOrNull(j, "instruction"), 4000);
        if (name == null || instruction == null) throw new IllegalStateException("AI 가 초안을 만들지 못했습니다. 설명을 조금 더 구체적으로 적어 보세요");
        return new TemplateDraft(name, instruction, j.path("external").asBoolean(false));
    }

    /** 기록에 나오는 회사·고객사·사내 시스템 이름 중 내보내기 전에 지울 것 */
    public List<MaskSuggestion> suggestMasks() {
        StringBuilder in = new StringBuilder();
        Set<String> existing = new HashSet<>();
        for (MaskRule r : settings.maskRules()) existing.add(r.pattern.toLowerCase(Locale.ROOT));
        in.append("## 저장소\n");
        for (Repo r : repos.findAll()) {
            in.append("- ").append(r.name);
            if (r.projectName != null) in.append(" / 프로젝트: ").append(r.projectName);
            if (r.clientName != null) in.append(" / 고객사: ").append(r.clientName);
            in.append('\n');
        }
        in.append("\n## 커밋 제목 (최근)\n");
        for (CommitLog c : commits.search(null, null, null, null, null, null, null, 80, 0)) in.append("- ").append(c.firstLine()).append('\n');
        in.append("\n## 작업 제목\n");
        for (WorkItem w : items.listPage(null, null, 60, 0)) in.append("- ").append(w.title).append('\n');
        in.append("\n## 문서 제목\n");
        for (Document d : docs.findAll().stream().limit(20).toList()) in.append("- ").append(d.title).append('\n');
        in.append("\n## 이미 있는 정제 규칙\n");
        for (MaskRule r : settings.maskRules()) in.append("- ").append(r.pattern).append(" → ").append(r.replacement).append('\n');
        String source = in.toString();
        if (source.length() < 40) throw new IllegalStateException("아직 살펴볼 기록이 없습니다. 저장소를 등록하고 분석이 끝난 뒤 다시 시도하세요");

        JsonNode j = JsonExtractor.extract(om, llm.complete(LlmTask.SUGGEST, Prompts.SUGGEST_MASKS.text(), source).text());
        String haystack = source.toLowerCase(Locale.ROOT);
        List<MaskSuggestion> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode t : j.path("terms")) {
            String term = clip(JsonExtractor.textOrNull(t, "term"), 60);
            String rep = clip(JsonExtractor.textOrNull(t, "replacement"), 60);
            if (term == null || rep == null || term.length() < 2) continue;
            String key = term.toLowerCase(Locale.ROOT);
            // 기록에 실제로 있는 말만 (AI 가 지어낸 이름은 버림), 이미 있는 규칙·중복은 제외
            if (!haystack.contains(key) || existing.contains(key) || !seen.add(key)) continue;
            out.add(new MaskSuggestion(term, rep, Optional.ofNullable(clip(JsonExtractor.textOrNull(t, "reason"), 120)).orElse("")));
            if (out.size() >= MAX_TERMS) break;
        }
        return out;
    }

    private static String clip(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.strip();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
