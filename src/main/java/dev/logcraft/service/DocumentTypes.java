package dev.logcraft.service;

import dev.logcraft.domain.DocTemplate;
import dev.logcraft.domain.DocType;
import dev.logcraft.mapper.DocTemplateMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 만들 수 있는 문서 종류 = 기본 종류 + 사용자가 정의한 종류.
 * 사용자 정의 종류의 코드는 "T" + id (예: T3).
 */
@Service
public class DocumentTypes {

    public record Kind(String code, String label, boolean external, Long templateId, String instruction) {
        public boolean custom() {
            return templateId != null;
        }

        /** 내보낼 때 폴더 이름 */
        public String folder() {
            return custom() ? "custom-" + templateId : code.toLowerCase();
        }
    }

    private final DocTemplateMapper templates;

    public DocumentTypes(DocTemplateMapper templates) {
        this.templates = templates;
    }

    public List<Kind> list() {
        List<Kind> out = new ArrayList<>();
        for (String code : DocType.ORDER) out.add(new Kind(code, DocType.label(code), DocType.isExternal(code), null, null));
        for (DocTemplate t : templates.findAll()) out.add(custom(t));
        return out;
    }

    public Optional<Kind> find(String code) {
        if (code == null) return Optional.empty();
        if (DocType.ORDER.contains(code)) return Optional.of(new Kind(code, DocType.label(code), DocType.isExternal(code), null, null));
        if (code.matches("T\\d+")) {
            DocTemplate t = templates.find(Long.parseLong(code.substring(1)));
            if (t != null) return Optional.of(custom(t));
        }
        return Optional.empty();
    }

    /** 이 종류로 문서를 쓰게 하는 지시문 */
    public String systemPrompt(Kind k, String focus, String language) {
        return k.custom() ? Prompts.customDocument(k.label(), k.instruction(), k.external(), focus, language)
                : Prompts.document(k.code(), focus, language);
    }

    public DocTemplate save(String name, String instruction, boolean external) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("문서 종류 이름을 적어 주세요");
        if (instruction == null || instruction.isBlank()) throw new IllegalArgumentException("어떻게 써야 하는지 지시를 적어 주세요");
        DocTemplate t = new DocTemplate();
        t.name = name.trim().length() > 100 ? name.trim().substring(0, 100) : name.trim();
        t.instruction = instruction.strip().length() > 4000 ? instruction.strip().substring(0, 4000) : instruction.strip();
        t.isExternal = external;
        templates.insert(t);
        return t;
    }

    public void delete(long id) {
        templates.delete(id);
    }

    private static Kind custom(DocTemplate t) {
        return new Kind("T" + t.id, t.name, t.isExternal, t.id, t.instruction);
    }
}
