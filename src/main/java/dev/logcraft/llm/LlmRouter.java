package dev.logcraft.llm;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.LlmCall;
import dev.logcraft.mapper.UsageMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 일의 종류에 따라 설정된 엔진을 고른다. 커밋 분석(코드 읽음)과 나머지(요약 텍스트만)를 따로 설정할 수 있다. */
@Component
public class LlmRouter {

    private static final Logger log = LoggerFactory.getLogger(LlmRouter.class);
    private final Map<String, LlmEngine> engines;
    private final RuntimeConfig cfg;
    private final UsageMapper usage;

    public LlmRouter(List<LlmEngine> engines, RuntimeConfig cfg, UsageMapper usage) {
        this.engines = engines.stream().collect(Collectors.toMap(LlmEngine::name, Function.identity()));
        this.cfg = cfg;
        this.usage = usage;
    }

    public LlmEngine engineFor(LlmTask task) {
        String name = task.readsCode() ? cfg.commitEngine() : cfg.writerEngine();
        LlmEngine e = engines.get(name);
        if (e == null) throw new LlmException("알 수 없는 LLM 엔진: " + name + " (사용 가능: " + engines.keySet() + ")");
        return e;
    }

    public Result complete(LlmTask task, String system, String user) {
        return complete(task, system, user, false);
    }

    /** @param automatic 스케줄러·훅이 부른 호출이면 true (하루 한도에 셈) */
    public Result complete(LlmTask task, String system, String user, boolean automatic) {
        LlmEngine e = engineFor(task);
        long t0 = System.currentTimeMillis();
        LlmUsageCapture.take(); // 이전 값이 남아 있지 않게
        String text = null;
        RuntimeException failure = null;
        try {
            text = e.complete(task, system, InputFrame.wrap(user));
            return new Result(text == null ? "" : text, e.modelLabel(task));
        } catch (RuntimeException ex) {
            failure = ex;
            throw ex;
        } finally {
            long elapsed = System.currentTimeMillis() - t0;
            record(task, e, automatic, failure, elapsed);
            log.info("LLM {} via {} ({} ms, in {} chars, out {} chars{})", task, e.name(), elapsed,
                    system.length() + user.length(), text == null ? 0 : text.length(), failure == null ? "" : ", 실패");
        }
    }

    private void record(LlmTask task, LlmEngine e, boolean automatic, RuntimeException failure, long elapsed) {
        // 명령을 아예 실행하지 못한 경우(설정 문제)는 사용량을 쓰지 않았으므로 기록하지 않는다
        LlmUsageCapture.Usage u = LlmUsageCapture.take();
        if (failure instanceof LlmUnavailableException && !(failure instanceof LlmRateLimitException) && u == null) return;
        try {
            LlmCall c = new LlmCall();
            c.task = task.name();
            c.engine = e.name();
            c.model = u != null && u.model() != null ? u.model() : e.modelLabel(task);
            c.automatic = automatic;
            c.success = failure == null;
            if (u != null) {
                c.inputTokens = u.inputTokens();
                c.outputTokens = u.outputTokens();
                c.cacheCreationTokens = u.cacheCreationTokens();
                c.cacheReadTokens = u.cacheReadTokens();
                c.costUsd = u.costUsd();
            }
            c.durationMs = u != null && u.durationMs() != null ? u.durationMs() : elapsed;
            if (failure != null) {
                String m = String.valueOf(failure.getMessage());
                c.error = m.length() > 900 ? m.substring(0, 900) : m;
            }
            usage.insert(c);
        } catch (Exception ex) {
            log.warn("사용량 기록 실패: {}", ex.getMessage());
        }
    }

    public String describe() {
        return "커밋 분석: " + cfg.commitEngine() + " / 작성·비서: " + cfg.writerEngine();
    }

    public record Result(String text, String model) {}
}
