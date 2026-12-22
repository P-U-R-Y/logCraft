package dev.logcraft.service;

import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.config.RuntimeConfig.Keys;
import dev.logcraft.domain.ExportLog;
import dev.logcraft.domain.MaskRule;
import dev.logcraft.domain.Repo;
import dev.logcraft.git.PathNormalizer;
import dev.logcraft.llm.ClaudeCliEngine;
import dev.logcraft.llm.CliProcess;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SettingsMapper;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 설정 화면의 규칙: 커밋 이메일, 정제(가림) 규칙, 동작 설정의 검증과 저장, LLM 연결 확인.
 * 화면 컨트롤러는 요청을 받아 이 결과를 보여 주기만 한다.
 */
@Service
public class SettingsService {

    /** 동작 설정 화면에서 받는 값 (이 밖의 이름은 무시한다) */
    static final List<String> RUNTIME_FIELDS = List.of(Keys.COMMIT_ENGINE, Keys.WRITER_ENGINE, Keys.CLAUDE_PATH,
            Keys.CLAUDE_MODEL, Keys.CLAUDE_COMMIT_MODEL, Keys.ANTHROPIC_MODEL, Keys.ANTHROPIC_COMMIT_MODEL, Keys.CODEX_PATH,
            Keys.CODEX_MODEL, Keys.OLLAMA_BASE_URL, Keys.OLLAMA_MODEL, Keys.BATCH_SIZE, Keys.EXPORT_PATH, Keys.EXPORT_TIME,
            Keys.ROLES, Keys.QUICK_PROMPTS);
    /** 체크박스: 체크하지 않으면 값이 오지 않으므로 없으면 false 로 저장한다 */
    static final List<String> RUNTIME_CHECKBOXES = List.of(Keys.AUTO_GROUP, Keys.EXPORT_ENABLED, Keys.EXPORT_PUSH, Keys.EXPORT_LLM_REWRITE);

    private static final Pattern EMAIL = Pattern.compile("[^\\s@]{1,64}@[^\\s@]{1,190}\\.[^\\s@]{1,63}");
    private static final int MASK_MAX = 200;

    private final SettingsMapper settings;
    private final RepoMapper repos;
    private final CommitMapper commits;
    private final ScanService scan;
    private final RuntimeConfig cfg;
    private final LlmRouter llm;
    private final ClaudeCliEngine claude;
    private final SecurityAudit audit;

    public SettingsService(SettingsMapper settings, RepoMapper repos, CommitMapper commits, ScanService scan,
                           RuntimeConfig cfg, LlmRouter llm, ClaudeCliEngine claude, SecurityAudit audit) {
        this.settings = settings;
        this.repos = repos;
        this.commits = commits;
        this.scan = scan;
        this.cfg = cfg;
        this.llm = llm;
        this.claude = claude;
        this.audit = audit;
    }

    /** 설정 화면에 보이는 저장된 값들 */
    /** @param ruleProblems 동작하지 않는 정제 규칙(id → 이유). 예전 버전에서 검사 없이 저장된 규칙도 여기서 드러난다 */
    /** @param security 최근 30일 보안 기록 (종류별 합계) */
    public record View(List<String> emails, List<MaskRule> rules, Map<Long, String> ruleProblems,
                       List<ExportLog> recentExports, String engine,
                       String claudeCommand, boolean claudeIsolated, long oldPromptCount,
                       List<SecurityAudit.Summary> security) {}

    public View view() {
        List<MaskRule> rules = settings.maskRules();
        Map<Long, String> problems = new LinkedHashMap<>();
        for (MaskRule r : rules) {
            String p = Sanitizer.problem(r.pattern, r.replacement, r.isRegex);
            if (p != null) problems.put(r.id, p);
        }
        return new View(settings.authorEmails(), rules, problems, settings.recentExports(), llm.describe(),
                claude.describeCommand(), claude.isolated(), commits.countOldPrompt(Prompts.COMMIT_ANALYSIS.label()),
                audit == null ? List.of() : audit.recent(30));
    }

    /** 지금 쓰는 LLM 엔진 설명 (홈 화면 한 줄) */
    public String engineDescription() {
        return llm.describe();
    }

    // ------------------------------------------------------------ 커밋 이메일
    public List<String> authorEmails() {
        return settings.authorEmails();
    }

    /**
     * 내 커밋을 찾는 이메일 추가. 소문자로 저장하고, 추가되면 활성 저장소를 백그라운드에서 다시 모은다.
     * @return 새로 추가했으면 true, 이미 있던 이메일이면 false
     */
    public boolean addAuthorEmail(String email) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(e).matches()) throw new IllegalArgumentException("이메일 형식이 아닙니다: " + email);
        if (settings.authorEmails().contains(e)) return false;
        settings.addAuthorEmail(e);
        for (Repo r : repos.findActive()) scan.scanAndAnalyzeAsync(r.id);
        return true;
    }

    public void removeAuthorEmail(String email) {
        settings.removeAuthorEmail(email);
    }

    // ------------------------------------------------------------ 정제 규칙
    public void addMaskRule(String pattern, String replacement, boolean isRegex) {
        if (pattern == null || pattern.isBlank()) throw new IllegalArgumentException("찾을 말을 적어 주세요");
        if (pattern.length() > MASK_MAX || (replacement != null && replacement.length() > MASK_MAX)) {
            throw new IllegalArgumentException("찾을 말과 바꿀 말은 " + MASK_MAX + "자 안으로 적어 주세요");
        }
        String problem = Sanitizer.problem(pattern.strip(), replacement == null ? "" : replacement.strip(), isRegex);
        if (problem != null) throw new IllegalArgumentException(problem);
        MaskRule r = new MaskRule();
        r.pattern = pattern.strip();
        r.replacement = replacement == null ? "" : replacement.strip();
        r.isRegex = isRegex;
        settings.addMaskRule(r);
    }

    /** AI 가 제안한 후보 중 사용자가 고른 것: 화면 폼의 pick_N(고름)·term_N·replacement_N */
    public int addPickedMaskRules(Map<String, String> form) {
        int added = 0;
        for (String k : form.keySet()) {
            if (!k.startsWith("pick_")) continue;
            String i = k.substring(5);
            addMaskRule(form.get("term_" + i), form.get("replacement_" + i), false);
            added++;
        }
        if (added == 0) throw new IllegalArgumentException("추가할 후보를 하나 이상 고르세요");
        return added;
    }

    public void removeMaskRule(long id) {
        settings.removeMaskRule(id);
    }

    // ------------------------------------------------------------ 동작 설정
    /** 화면의 동작 설정을 검증해 저장한다. 잘못된 값이 하나라도 있으면 아무것도 저장하지 않는다 */
    public void saveRuntime(Map<String, String> form) {
        Map<String, String> v = new LinkedHashMap<>();
        for (String k : RUNTIME_FIELDS) {
            if (form.containsKey(k)) v.put(k, form.get(k));
        }
        for (String k : RUNTIME_CHECKBOXES) v.put(k, String.valueOf(form.containsKey(k)));

        for (String e : List.of(Keys.COMMIT_ENGINE, Keys.WRITER_ENGINE)) {
            if (v.get(e) != null && !cfg.engines().contains(v.get(e))) {
                throw new IllegalArgumentException("알 수 없는 엔진: " + v.get(e));
            }
        }
        RuntimeConfig.validateClaudePath(v.get(Keys.CLAUDE_PATH));
        RuntimeConfig.validateToolPath(v.get(Keys.CODEX_PATH), "codex");
        String t = v.getOrDefault(Keys.EXPORT_TIME, "");
        if (!t.isBlank() && !t.matches("([01]\\d|2[0-3]):[0-5]\\d")) throw new IllegalArgumentException("내보내기 시각은 23:00 처럼 적어 주세요");
        String bs = v.getOrDefault(Keys.BATCH_SIZE, "");
        if (!bs.isBlank() && !bs.matches("\\d{1,2}")) throw new IllegalArgumentException("한 번에 분석할 커밋 수는 1~50 사이 숫자로 적어 주세요");
        validateExportPath(v.getOrDefault(Keys.EXPORT_PATH, ""));
        boolean before = cfg.exportEnabled();
        String target = cfg.exportPath();
        cfg.save(v);
        // 방금 켰거나 저장소를 바꿨으면 지금부터 센다: 어젯밤 것을 '놓쳤다'며 저장하자마자 올리지 않게
        if (cfg.exportEnabled() && (!before || !cfg.exportPath().equals(target))) cfg.markExportSince(OffsetDateTime.now());
    }

    /** 내보내기 저장소: git clone 한 폴더여야 하고, 분석 대상 저장소와 같으면 안 된다(내보내기 커밋이 다시 분석돼 무한 반복) */
    private void validateExportPath(String path) {
        if (path.isBlank()) return;
        Path dir = CliProcess.toPath(path);
        if (dir == null || !Files.isDirectory(dir)) {
            throw new IllegalArgumentException("내보내기 폴더가 없습니다: " + path + " (먼저 git clone 한 뒤 그 폴더를 적어 주세요)");
        }
        if (!Files.exists(dir.resolve(".git"))) {
            throw new IllegalArgumentException("git 저장소가 아닙니다: " + path + " (git clone 으로 받은 폴더를 적어 주세요)");
        }
        String norm = PathNormalizer.normalize(path);
        for (Repo r : repos.findAll()) {
            if (norm.equals(PathNormalizer.normalize(r.localPath))) {
                throw new IllegalArgumentException("내보내기 폴더가 분석 대상 저장소(" + r.name + ")와 같습니다. 다른 폴더를 고르세요");
            }
        }
    }

    // ------------------------------------------------------------ 연결
    /** 지금 설정으로 LLM 에 짧게 물어본다 */
    public LlmRouter.Result testConnection() {
        return llm.complete(LlmTask.PING, "OK 라고만 답하세요.", "연결 테스트");
    }
}
