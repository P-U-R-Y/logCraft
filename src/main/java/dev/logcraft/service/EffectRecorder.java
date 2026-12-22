package dev.logcraft.service;

import dev.logcraft.mapper.EffectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicBoolean;

/** 효과 측정에 쓰는 사실을 남긴다. 기록에 실패해도 원래 일(분석·화면)은 멈추지 않는다 */
@Service
public class EffectRecorder {

    private static final Logger log = LoggerFactory.getLogger(EffectRecorder.class);
    private final EffectMapper mapper;
    private final AtomicBoolean opened = new AtomicBoolean();

    public EffectRecorder(EffectMapper mapper) {
        this.mapper = mapper;
    }

    /** 1분에 한 번. PC 가 잠든 동안은 돌지 않으므로 실제로 일할 수 있던 시간만 쌓인다 (fixedRate 는 깨어난 뒤 몰아서 돌아 쓰지 않는다) */
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void tick() {
        quietly(() -> mapper.addRun(LocalDate.now(), 1, opened.getAndSet(false)));
    }

    /** 사람이 화면을 열었다. 횟수는 새로고침으로 부풀려지므로 '연 날'만 남긴다 */
    public void screenOpened() {
        if (opened.compareAndSet(false, true)) quietly(() -> mapper.addRun(LocalDate.now(), 0, true));
    }

    /** 확정하지 않은 AI 초안을 사용자가 지운다 (지우기 직전에 부른다) */
    public void draftRemoved(long workItemId) {
        quietly(() -> mapper.recordRemovedDraft(workItemId));
    }

    public void networkLost() {
        quietly(mapper::openOutage);
    }

    /** LLM 이 응답했다. 끊겨 있었으면 돌아온 것으로 닫는다 */
    public void networkBack(boolean automatic) {
        quietly(() -> mapper.closeOutage(automatic));
    }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.warn("효과 기록을 남기지 못했습니다: {}", e.getMessage());
        }
    }
}
