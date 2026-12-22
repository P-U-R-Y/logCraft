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
    /** logCraft 로 먼저 정리한 비교인지 (순서를 번갈아 잰다) */
    public boolean toolFirst;
    public OffsetDateTime manualStart;
    public OffsetDateTime manualEnd;
    public OffsetDateTime toolStart;
    public OffsetDateTime toolEnd;

    // 조회용
    public String repoName;

    /** FIRST(첫 번째 재는 중) → READY(두 번째 차례) → SECOND(재는 중) → DONE */
    public String step() {
        if ((toolFirst ? toolEnd : manualEnd) == null) return "FIRST";
        if ((toolFirst ? manualStart : toolStart) == null) return "READY";
        return (toolFirst ? manualEnd : toolEnd) == null ? "SECOND" : "DONE";
    }

    public boolean running() {
        return "FIRST".equals(step()) || "SECOND".equals(step());
    }

    /** 지금 재고 있거나 다음에 잴 쪽이 logCraft 인지 */
    public boolean toolTurn() {
        return "FIRST".equals(step()) == toolFirst;
    }

    public boolean done() {
        return "DONE".equals(step());
    }

    public long manualSeconds() {
        return manualEnd == null ? 0 : Duration.between(manualStart, manualEnd).toSeconds();
    }

    public long toolSeconds() {
        return toolEnd == null ? 0 : Duration.between(toolStart, toolEnd).toSeconds();
    }
}
