package dev.logcraft.domain;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 같은 커밋 묶음을 손으로 정리한 시간과 logCraft 로 정리한 시간 (한 쌍) */
public class EffectTrial {
    public Long id;
    public Long repositoryId;
    public LocalDate periodFrom;
    public LocalDate periodTo;
    public int commits;
    public OffsetDateTime manualStart;
    public OffsetDateTime manualEnd;
    public OffsetDateTime toolStart;
    public OffsetDateTime toolEnd;

    // 조회용
    public String repoName;

    /** MANUAL(손으로 재는 중) → READY(logCraft 차례) → TOOL(재는 중) → DONE */
    public String step() {
        if (manualEnd == null) return "MANUAL";
        if (toolStart == null) return "READY";
        return toolEnd == null ? "TOOL" : "DONE";
    }

    public boolean running() {
        return "MANUAL".equals(step()) || "TOOL".equals(step());
    }

    public long manualSeconds() {
        return manualEnd == null ? 0 : Duration.between(manualStart, manualEnd).toSeconds();
    }

    public long toolSeconds() {
        return toolEnd == null ? 0 : Duration.between(toolStart, toolEnd).toSeconds();
    }
}
