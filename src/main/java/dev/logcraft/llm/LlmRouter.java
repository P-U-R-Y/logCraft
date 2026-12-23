package dev.logcraft.llm;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.LlmCall;
import dev.logcraft.mapper.UsageMapper;
import dev.logcraft.service.SecurityAudit;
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
    private final SecurityAudit audit;

    public LlmRouter(List<LlmEngine> engines, RuntimeConfig cfg, UsageMapper usage, SecurityAudit audit) {
        this.audit = audit;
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

    /**
     * 모든 LLM 호출이 지나는 곳. 엔진에 넘기기 직전에 비밀값을 가리므로, 어떤 기능이 무엇을 넣든(커밋 메시지 원문,
     * 직접 적은 답·메모·질문, 문서) 가리지 않은 채로는 나가지 않는다. 입력을 만드는 쪽이 챙기기를 기대하지 않는다.
     * @param automatic 스케줄러·훅이 부른 호출이면 true (하루 한도에 셈)
     */
    public Result complete(LlmTask task, String rawSystem, String rawUser, boolean automatic) {
        LlmEngine e = engineFor(task);
        String system = SecretRedactor.redact(rawSystem);   // 직접 만든 문서 종류의 작성 지시가 들어간다
        String user = SecretRedactor.redact(rawUser);
        int hidden = SecretRedactor.count(system) + SecretRedactor.count(user) - SecretRedactor.count(rawSystem) - SecretRedactor.count(rawUser);
        if (hidden > 0) audit.record(SecurityAudit.Kind.SECRET_REDACTED, hidden, task.label() + " 입력 (" + hidden + "개)");
        long t0 = System.currentTimeMillis();
        LlmUsageCapture.take(); // 이전 값이 남아 있지 않게
        String text = null;
        RuntimeException failure = null;
        try {
            text = e.complete(task, system, InputFrame.wrap(user));
            return new Result(text == null ? "" : text, e.modelLabel(task));
        } catch (RuntimeException ex) {
            failure = network(e, ex);
            throw failure;
        } finally {
            long elapsed = System.currentTimeMillis() - t0;
            record(task, e, automatic, failure, elapsed);
            log.info("LLM {} via {} ({} ms, in {} chars, out {} chars{})", task, e.name(), elapsed,
                    system.length() + user.length(), text == null ? 0 : text.length(), failure == null ? "" : ", 실패");
        }
    }

    /** 기다리면 풀릴 문제를 한곳에서 가려낸다. Ollama 는 이 PC 의 프로그램이라 연결 실패가 네트워크 문제가 아니다 */
    private static RuntimeException network(LlmEngine e, RuntimeException ex) {
        if (!(ex instanceof LlmException) || ex instanceof LlmRateLimitException || e.name().equals("ollama")) return ex;
        return LlmNetworkException.looksLike(ex.getMessage()) ? new LlmNetworkException(ex.getMessage(), ex) : ex;
    }

    private void record(LlmTask task, LlmEngine e, boolean automatic, RuntimeException failure, long elapsed) {
        // 명령을 아예 실행하지 못한 경우(설정 문제)는 사용량을 쓰지 않았으므로 기록하지 않는다
        LlmUsageCapture.Usage u = LlmUsageCapture.take();
        if (failure instanceof LlmNetworkException) return;   // 재시도가 하루 한도를 깎지 않게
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

    /** 화면에 보이는 엔진 이름 */
    public static final Map<String, String> LABELS = Map.of(
            "claude-cli", "Claude Code", "codex-cli", "Codex", "anthropic", "Anthropic API",
            "ollama", "Ollama (내 PC 모델)", "mock", "mock (테스트용 가짜 응답)", "demo", "데모 엔진");

    private static String label(String engine) {
        return LABELS.getOrDefault(engine, engine);
    }

    public String describe() {
        String commit = label(cfg.commitEngine()), writer = label(cfg.writerEngine());
        return commit.equals(writer) ? commit : commit + " (커밋 분석), " + writer + " (나머지)";
    }

    public record Result(String text, String model) {}
}
