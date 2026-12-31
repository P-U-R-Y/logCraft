package dev.logcraft.service;

import java.time.LocalDate;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.llm.SecretRedactor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Repo;
import dev.logcraft.git.GitScanner;
import dev.logcraft.llm.JsonExtractor;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.llm.LlmNetworkException;
import dev.logcraft.llm.LlmRateLimitException;
import dev.logcraft.support.FailureLog;
import dev.logcraft.llm.LlmUnavailableException;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.RepoMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** 커밋 메시지와 diff를 LLM으로 분석해 요약·중요도·성과 문장 초안을 만든다. diff 원문은 저장하지 않는다. */
@Service
public class AnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);
    private static final Set<String> VALUES = Set.of("상", "중", "하", "대상 아님");

    private final CommitMapper commits;
    private final RepoMapper repos;
    private final GitScanner git;
    private final LlmRouter llm;
    private final ObjectMapper om;
    private final AppProperties.Analysis props;
    private final UsageService usage;
    private final RuntimeConfig cfg;
    private final SecurityAudit audit;
    private final EffectRecorder effect;
    private final AtomicBoolean running = new AtomicBoolean(false);
    /** LLM을 부를 수 없을 때의 마지막 오류 (화면 상단에 표시). 분석이 한 번 성공하면 지워진다. */
    private volatile String lastEngineError;

    public String lastEngineError() {
        return lastEngineError;
    }

    public AnalysisService(CommitMapper commits, RepoMapper repos, GitScanner git, LlmRouter llm, ObjectMapper om,
                           AppProperties app, UsageService usage, RuntimeConfig cfg, SecurityAudit audit,
                           EffectRecorder effect) {
        this.effect = effect;
        this.audit = audit;
        this.usage = usage;
        this.cfg = cfg;
        this.commits = commits;
        this.repos = repos;
        this.git = git;
        this.llm = llm;
        this.om = om;
        this.props = app.analysis();
    }

    /** 타임라인 검색 한 쪽과 전체 개수 */
    public List<CommitLog> search(Long repoId, LocalDate from, LocalDate to, String category,
                             String resumeValue, String status, String q, int limit, int offset) {
        return commits.search(repoId, from, to, category, resumeValue, status, q, limit, offset);
    }

    public long countSearch(Long repoId, LocalDate from, LocalDate to, String category, String resumeValue, String status, String q) {
        return commits.countSearch(repoId, from, to, category, resumeValue, status, q);
    }

    /** 예전 버전 프롬프트로 분석한 커밋을 다시 분석 대기로. 몇 개를 돌렸는지 */
    public int resetOldPromptAnalyses() {
        return commits.resetOldPrompt(Prompts.COMMIT_ANALYSIS.label());
    }

    public boolean isRunning() {
        return running.get();
    }

    /** 자동 분석(스케줄러·훅). 하루 한도, 쉬는 시간, 사용량 한도 대기를 지킨다. */
    public int processPending() {
        return processPending(true);
    }

    /** 연결이 안 될 때 다음에 다시 시도할 시각 (문제가 없으면 null). 1분, 2분, 4분 … 30분 간격 */
    private volatile Instant retryAt;
    private final AtomicInteger networkFailures = new AtomicInteger();

    /** 네트워크가 돌아오기를 기다리는 중이면 다음 시도 시각, 아니면 null */
    public Instant waitingForNetworkUntil() {
        return retryAt;
    }

    private void onNetworkFailure(String message) {
        effect.networkLost();
        long minutes = Math.min(30, 1L << Math.min(5, networkFailures.getAndIncrement()));
        if (retryAt == null) log.warn("LLM에 연결하지 못했습니다. 대기 커밋은 그대로 두고 알아서 다시 시도합니다: {}", message);
        retryAt = Instant.now().plusSeconds(minutes * 60);
    }

    private void onAnswered(boolean automatic) {
        effect.networkBack(automatic);
        if (retryAt != null) log.info("LLM 연결이 돌아왔습니다. 분석을 이어갑니다");
        retryAt = null;
        networkFailures.set(0);
        lastEngineError = null;
    }

    /**
     * PENDING 커밋을 batch-size 개 처리. 이미 돌고 있으면 건너뛴다.
     * @param automatic true면 하루 한도 등을 지키고, false(화면에서 직접 누름)면 한도를 무시한다
     */
    public int processPending(boolean automatic) {
        if (automatic && usage.automaticBlockedReason() != null) return 0;
        Instant wait = retryAt;
        if (automatic && wait != null && Instant.now().isBefore(wait)) return 0;
        if (!running.compareAndSet(false, true)) return 0;
        int done = 0;
        try {
            List<CommitLog> pending = commits.findPending(cfg.batchSize(), props.maxRetry());
            for (CommitLog c : pending) {
                if (automatic && usage.automaticBlockedReason() != null) break;
                if (analyze(c, automatic)) done++;
                // LLM을 부를 수 없거나, 연결이 끊겼거나, 한도에 걸림
                if (lastEngineError != null || retryAt != null || usage.pausedUntil() != null) break;
            }
        } finally {
            running.set(false);
        }
        return done;
    }

    public boolean analyzeNow(String hash) {
        CommitLog c = commits.find(hash);
        return c != null && analyze(c, false);
    }

    public int reviveEngineFailures() {
        return commits.resetEngineFailures();
    }

    public int retryAllFailed() {
        lastEngineError = null;
        return commits.resetAllFailed();
    }

    public void reanalyze(String hash) {
        commits.resetToPending(hash);
    }

    private boolean analyze(CommitLog c, boolean automatic) {
        try {
            Repo repo = repos.find(c.repositoryId);
            String diff = git.diffForAnalysis(repo.localPath, c.hash);
            String input = buildInput(repo, c, diff);
            LlmRouter.Result res = llm.complete(LlmTask.COMMIT_ANALYSIS, Prompts.COMMIT_ANALYSIS.text(), input, automatic);
            onAnswered(automatic);
            JsonNode j = JsonExtractor.extract(om, res.text());

            c.summary = JsonExtractor.textOrNull(j, "summary");
            c.category = clip(JsonExtractor.textOrNull(j, "type"), 30); // DB 칸 크기를 넘는 LLM 답이 실패로 이어지지 않게
            c.resumeValue = normalizeValue(JsonExtractor.textOrNull(j, "resume_value"));
            c.techTags = arrayOrEmpty(j.get("tech"));
            // 버전만 올린 것처럼 보여도 취약점 조치는 꼭 남긴다. AI 의 판단에만 맡기지 않는다
            if ("대상 아님".equals(c.resumeValue) && SECURITY_FIX.matcher(c.message).find()) c.resumeValue = "중";
            // 라이브러리 파일을 바꾼 것도: 이유를 적지 않은 커밋이라 AI 가 버리면, 같은 조치를 한 다른 프로젝트만 보고서에 남는다
            if ("대상 아님".equals(c.resumeValue) && c.files != null && LIBRARY_FILE.matcher(c.files).find()) c.resumeValue = "하";
            boolean notTarget = "대상 아님".equals(c.resumeValue);
            c.missing = notTarget ? "[]" : arrayOrEmpty(j.get("missing"));
            c.draft = notTarget ? null : JsonExtractor.textOrNull(j, "draft");
            c.analysis = j.toString();
            c.model = res.model();
            c.promptVersion = Prompts.COMMIT_ANALYSIS.label();
            c.firstAuto = automatic;
            commits.updateAnalysis(c);
            return true;
        } catch (LlmRateLimitException e) {
            // 구독 한도에 걸림: 커밋은 대기로 두고 자동 분석을 잠시 멈춘다
            usage.onRateLimit(e.getMessage());
            return false;
        } catch (LlmNetworkException e) {
            onNetworkFailure(e.getMessage());
            return false;
        } catch (LlmUnavailableException e) {
            // 커밋 탓이 아니므로 '실패'로 표시하지 않고 대기 상태로 둔다
            if (!e.getMessage().equals(lastEngineError)) log.warn("LLM을 부를 수 없습니다: {}", e.getMessage());
            lastEngineError = e.getMessage();
            return false;
        } catch (Exception e) {
            FailureLog.warn(log, "커밋 " + c.shortHash() + " 분석 실패", e);
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            commits.markFailed(c.hash, msg.length() > 1000 ? msg.substring(0, 1000) : msg);
            return false;
        }
    }

    /** 커밋 메시지에 보안 취약점 조치라고 적혀 있는지 */
    private static final Pattern SECURITY_FIX = Pattern.compile("(?i)\\bCVE-\\d{4}-\\d{4,}|취약점|vulnerabilit(?:y|ies)|보안 ?패치|security (?:patch|fix)");

    /** 바뀐 파일에 라이브러리(jar)가 있는지. 빌드 도구가 쓰는 wrapper 는 뺀다. V11 과 같은 기준 */
    private static final Pattern LIBRARY_FILE = Pattern.compile("(?i)(?<!-wrapper)\\.jar\"");

    private String buildInput(Repo repo, CommitLog c, String diff) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("저장소: ").append(repo.name);
        if (repo.projectName != null) sb.append(" / 프로젝트: ").append(repo.projectName);
        if (repo.myRole != null) sb.append(" / 내 역할: ").append(repo.myRole);
        sb.append("\n브랜치: ").append(c.branch == null ? "(알 수 없음)" : c.branch);
        sb.append("\n커밋: ").append(c.shortHash()).append(" (").append(c.committedAt.toLocalDate()).append(")\n\n");
        // 커밋 메시지와 diff 는 외부 LLM 으로 나가므로 비밀값을 먼저 가린다
        String message = SecretRedactor.redact(c.message);
        sb.append("## 커밋 메시지\n").append(message).append("\n\n");
        sb.append("## 변경 파일 (+추가/-삭제 줄)\n");
        JsonNode files = om.readTree(c.files == null ? "[]" : c.files);
        for (JsonNode f : files) {
            sb.append("- ").append(f.path("path").asString(""))
                    .append(" (+").append(f.path("insertions").asInt()).append("/-").append(f.path("deletions").asInt()).append(")");
            if (f.path("excluded").asBoolean(false)) sb.append(" [분석 제외]");
            sb.append('\n');
        }
        String safeDiff = SecretRedactor.redact(diff);
        sb.append("\n## diff\n").append(safeDiff);
        // 이번에 가린 개수만 남긴다 (값은 남기지 않는다). 원문에 원래 있던 표시는 빼고 센다
        int hidden = SecretRedactor.count(message) - SecretRedactor.count(c.message)
                + SecretRedactor.count(safeDiff) - SecretRedactor.count(diff);
        if (hidden > 0) audit.record(SecurityAudit.Kind.SECRET_REDACTED, hidden, repo.name + " 커밋 " + c.shortHash() + " (" + hidden + "개)");
        return sb.toString();
    }

    private String arrayOrEmpty(JsonNode n) {
        if (n == null || !n.isArray()) return "[]";
        ArrayNode out = om.createArrayNode();
        n.forEach(x -> {
            String s = x.asString("").trim();
            if (!s.isEmpty()) out.add(s);
        });
        return out.toString();
    }

    private static String clip(String s, int max) {
        return s == null ? null : (s.length() > max ? s.substring(0, max) : s);
    }

    private static String normalizeValue(String v) {
        if (v == null) return "하";
        String s = v.replace(" ", "");
        if (s.startsWith("대상")) return "대상 아님";
        for (String x : VALUES) if (x.equals(s)) return x;
        return "하";
    }
}
