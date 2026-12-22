package dev.logcraft.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import dev.logcraft.llm.CliProcess;
import dev.logcraft.mapper.UsageMapper;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * 화면에서 바꾸는 설정. 화면에서 저장한 값(DB)이 있으면 그 값을, 없으면 application.yml 값을 쓴다.
 * 그래서 yml 을 고치고 다시 빌드할 필요 없이 설정 화면에서 바로 바꿀 수 있다.
 * (API 키 같은 비밀값은 여기에 두지 않고 환경 변수로만 받는다)
 */
@Component
public class RuntimeConfig {

    /** 화면에서 바꿀 수 있는 설정의 이름 (DB settings 표의 cfg.이름). 이 밖의 이름은 저장하지 않는다 */
    public static final class Keys {
        public static final String COMMIT_ENGINE = "commit-engine";
        public static final String WRITER_ENGINE = "writer-engine";
        public static final String CLAUDE_PATH = "claude-path";
        public static final String CLAUDE_MODEL = "claude-model";
        public static final String CLAUDE_COMMIT_MODEL = "claude-commit-model";
        public static final String ANTHROPIC_MODEL = "anthropic-model";
        public static final String ANTHROPIC_COMMIT_MODEL = "anthropic-commit-model";
        public static final String CODEX_PATH = "codex-path";
        public static final String CODEX_MODEL = "codex-model";
        public static final String OLLAMA_BASE_URL = "ollama-base-url";
        public static final String OLLAMA_MODEL = "ollama-model";
        public static final String BATCH_SIZE = "batch-size";
        public static final String EXPORT_PATH = "export-path";
        public static final String EXPORT_TIME = "export-time";
        public static final String EXPORT_ENABLED = "export-enabled";
        public static final String EXPORT_PUSH = "export-push";
        public static final String EXPORT_LLM_REWRITE = "export-llm-rewrite";
        public static final String ROLES = "roles";
        public static final String QUICK_PROMPTS = "quick-prompts";
        public static final String AUTO_GROUP = "auto-group";
        public static final String AUTOSTART_ASKED = "autostart-asked";
        public static final String THEME = "theme";
        public static final String DOC_LANG = "doc-lang";

        public static final Set<String> ALL = Set.of(
                AUTO_GROUP, AUTOSTART_ASKED, COMMIT_ENGINE, WRITER_ENGINE, CLAUDE_PATH, CLAUDE_MODEL, CLAUDE_COMMIT_MODEL, ANTHROPIC_MODEL, ANTHROPIC_COMMIT_MODEL, CODEX_PATH, CODEX_MODEL, OLLAMA_BASE_URL, OLLAMA_MODEL, BATCH_SIZE, EXPORT_PATH, EXPORT_TIME, EXPORT_ENABLED, EXPORT_PUSH, EXPORT_LLM_REWRITE, ROLES, QUICK_PROMPTS, THEME, DOC_LANG);

        private Keys() {
        }
    }


    public static final List<String> ENGINES = List.of("claude-cli", "codex-cli", "anthropic", "ollama", "mock");
    /** AI 비서 화면의 빠른 질문 기본값 ('버튼 이름 | 질문' 한 줄에 하나) */
    public static final String DEFAULT_QUICK_PROMPTS = String.join("\n",
            "최근 한 달 요약 | 최근 한 달 동안 한 일을 프로젝트별로 5줄 안에 요약해줘.",
            "주간 보고 초안 | 최근 7일 동안 한 작업으로 주간 보고 초안을 써줘. 주요 작업과 그 밖의 작업으로 나눠줘.",
            "영향이 큰 작업 | 영향이 가장 컸던 작업 3개를 고르고, 그렇게 판단한 근거를 알려줘.",
            "보강할 정보 | 기록을 더 구체적으로 만들려면 어떤 작업에 어떤 정보(수치·배경)를 보강하면 좋을지 목록으로 알려줘.",
            "기술별 정리 | 쓴 기술별로 어떤 작업에서 무엇을 했는지 정리해줘.");

    public record QuickPrompt(String label, String prompt) {}

    private final AppProperties app;
    private final UsageMapper store;
    private final boolean demo;

    public RuntimeConfig(AppProperties app, UsageMapper store,
                         @Value("${app.demo:false}") boolean demo) {
        this.app = app;
        this.store = store;
        this.demo = demo;
    }

    /** 고를 수 있는 엔진 (데모 모드에서는 demo 엔진도) */
    public List<String> engines() {
        if (!demo) return ENGINES;
        List<String> l = new ArrayList<>(ENGINES);
        l.add(0, "demo");
        return l;
    }

    private String get(String key) {
        try {
            String v = store.getSetting("cfg." + key);
            return v == null || v.isBlank() ? null : v.trim();
        } catch (Exception e) {
            return null; // DB 준비 전
        }
    }

    private static String or(String v, String def) {
        return v != null ? v : def;
    }

    // ------------------------------------------------------------ LLM
    public String commitEngine() {
        return or(get(Keys.COMMIT_ENGINE), app.llm().commitEngine());
    }

    public String writerEngine() {
        return or(get(Keys.WRITER_ENGINE), app.llm().writerEngine());
    }

    /** 화면에서 적은 claude 경로. 비어 있으면 null (자동으로 찾기 / yml 값) */
    public String claudePath() {
        return get(Keys.CLAUDE_PATH);
    }

    /**
     * 실제로 실행할 명령. 경로가 없으면 null (= 자동으로 찾기).
     * .cmd/.bat 은 Java 가 바로 실행하지 못하므로 cmd /c 로 감싼다.
     */
    public List<String> claudeCommand() {
        String yml = app.llm().claudeCli().path();
        String path = or(claudePath(), yml == null || yml.isBlank() ? null : yml.trim());
        if (path == null) return null;
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".cmd") || lower.endsWith(".bat") ? List.of("cmd", "/c", path) : List.of(path);
    }

    /**
     * 화면에서 적은 claude 경로 검사. 이 값은 실제로 실행되는 프로그램이 되므로,
     * 실제로 있는 파일이고 이름이 claude 로 시작할 때만 받는다.
     */
    public static void validateClaudePath(String path) {
        validateToolPath(path, "claude");
    }

    /** 실행 파일 경로 검사: 실제로 있는 파일이고 이름이 tool 로 시작해야 한다 (아무 프로그램이나 실행되지 않게) */
    public static void validateToolPath(String path, String tool) {
        if (path == null || path.isBlank()) return;
        Path p = CliProcess.toPath(path);
        if (p == null) throw new IllegalArgumentException("경로 형식이 올바르지 않습니다: " + path + " (예: C:\\Users\\me\\AppData\\Roaming\\npm\\" + tool + ".cmd)");
        Path fileName = p.getFileName();
        String name = fileName == null ? "" : fileName.toString().toLowerCase(Locale.ROOT);
        if (!name.startsWith(tool)) {
            throw new IllegalArgumentException(tool + " 경로는 " + tool + " 실행 파일(" + tool + ".exe, " + tool + ".cmd 등)을 가리켜야 합니다: " + path);
        }
        if (!Files.isRegularFile(p)) {
            throw new IllegalArgumentException("파일이 없습니다: " + path + " (Windows: where.exe " + tool + ", macOS·Linux: which " + tool + ")");
        }
    }

    /** 화면에서 적은 codex 경로. 비어 있으면 null (자동으로 찾기 / yml 값) */
    public String codexPath() {
        String yml = app.llm().codexCli() == null ? null : app.llm().codexCli().path();
        return or(get(Keys.CODEX_PATH), yml == null || yml.isBlank() ? null : yml.trim());
    }

    public String codexModel() {
        String yml = app.llm().codexCli() == null ? null : app.llm().codexCli().model();
        return or(get(Keys.CODEX_MODEL), yml);
    }

    /** 사용자가 엔진을 직접 정한 적이 있는지 (없으면 처음 실행 때 자동 감지 결과를 적용) */
    public boolean engineChosen() {
        return get(Keys.COMMIT_ENGINE) != null;
    }

    public String claudeModel() {
        return or(get(Keys.CLAUDE_MODEL), app.llm().claudeCli().model());
    }

    public String claudeCommitModel() {
        return or(get(Keys.CLAUDE_COMMIT_MODEL), app.llm().claudeCli().commitModel());
    }

    public String anthropicModel() {
        return or(get(Keys.ANTHROPIC_MODEL), app.llm().anthropic().model());
    }

    public String anthropicCommitModel() {
        return or(get(Keys.ANTHROPIC_COMMIT_MODEL), app.llm().anthropic().commitModel());
    }

    public String ollamaBaseUrl() {
        return or(get(Keys.OLLAMA_BASE_URL), app.llm().ollama().baseUrl());
    }

    public String ollamaModel() {
        return or(get(Keys.OLLAMA_MODEL), app.llm().ollama().model());
    }

    // ------------------------------------------------------------ 분석
    public int batchSize() {
        try {
            String v = get(Keys.BATCH_SIZE);
            return v == null ? app.analysis().batchSize() : Math.max(1, Math.min(50, Integer.parseInt(v)));
        } catch (NumberFormatException e) {
            return app.analysis().batchSize();
        }
    }

    /** 분석이 끝난 커밋을 알아서 작업 초안으로 묶을지 (기본 켜짐) */
    public boolean autoGroup() {
        return !"false".equals(get(Keys.AUTO_GROUP));
    }

    /** 'PC 를 켤 때 자동 시작'을 물어봤고 답했는지 */
    public boolean autostartAsked() {
        return "true".equals(get(Keys.AUTOSTART_ASKED));
    }

    // ------------------------------------------------------------ 내보내기
    /** 자동 내보내기. 내보내기 저장소를 정하지 않았으면 켜 두어도 하지 않는다 */
    public boolean exportEnabled() {
        if (!exportConfigured()) return false;
        String v = get(Keys.EXPORT_ENABLED);
        return v == null ? app.export().enabled() : Boolean.parseBoolean(v);
    }

    /** 매일 내보낼 시각. 잘못 적힌 값(예전 버전이 저장한 99:99 등)이면 기본값 */
    public LocalTime exportAt() {
        try {
            return LocalTime.parse(exportTime());
        } catch (DateTimeParseException e) {
            return LocalTime.of(23, 0);
        }
    }

    private static final String EXPORT_SINCE = "export_since";

    /** 자동 내보내기를 켜거나 저장소를 정한 시각 (모르면 null). 그 전의 시각은 놓친 것으로 치지 않는다 */
    public OffsetDateTime exportSince() {
        String v = store.getSetting(EXPORT_SINCE);
        try {
            return v == null || v.isBlank() ? null : OffsetDateTime.parse(v);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public void markExportSince(OffsetDateTime t) {
        store.setSetting(EXPORT_SINCE, t.toString());
    }

    public boolean exportConfigured() {
        String p = exportPath();
        return p != null && !p.isBlank();
    }

    public String exportPath() {
        String yml = app.export().localPath();
        return or(get(Keys.EXPORT_PATH), yml == null || yml.isBlank() ? null : yml.trim());
    }

    public boolean exportPush() {
        String v = get(Keys.EXPORT_PUSH);
        return v == null ? app.export().push() : Boolean.parseBoolean(v);
    }

    public boolean exportLlmRewrite() {
        String v = get(Keys.EXPORT_LLM_REWRITE);
        return v == null ? app.export().llmRewrite() : Boolean.parseBoolean(v);
    }

    // ------------------------------------------------------------ 화면
    public static final List<String> THEMES = List.of("system", "light", "dark");

    /** 화면 테마: system(OS 설정을 따름, 기본) / light / dark */
    public String theme() {
        String v = get(Keys.THEME);
        return v != null && THEMES.contains(v) ? v : "system";
    }

    public void setTheme(String theme) {
        if (!THEMES.contains(theme)) throw new IllegalArgumentException("테마는 system, light, dark 중 하나입니다");
        save(Map.of(Keys.THEME, theme));
    }

    /** 문서 만들기에서 마지막으로 고른 작성 언어 (다음에 기본으로 고른다) */
    public String docLang() {
        String v = get(Keys.DOC_LANG);
        return v == null ? "ko" : v;
    }

    public void setDocLang(String lang) {
        save(Map.of(Keys.DOC_LANG, lang));
    }

    /** 하루 한 번 자동 내보내기 시각 (HH:mm) */
    public String exportTime() {
        String yml = app.export().time();
        return or(get(Keys.EXPORT_TIME), yml == null || yml.isBlank() ? "23:00" : yml.trim());
    }

    // ------------------------------------------------------------ 문서
    /** 문서를 만들 때 고를 수 있는 '강조할 관점' 목록 (한 줄에 하나, 기본은 비어 있음. 문서 화면에서 직접 적어도 됨) */
    public List<String> focusPresets() {
        String v = get(Keys.ROLES); // 예전 이름의 키를 그대로 쓴다
        List<String> out = new ArrayList<>();
        if (v != null) for (String line : v.split("\\R")) if (!line.isBlank()) out.add(line.trim());
        return out;
    }

    public String focusPresetsText() {
        return String.join("\n", focusPresets());
    }

    /** AI 비서 화면의 빠른 질문 */
    public List<QuickPrompt> quickPrompts() {
        List<QuickPrompt> out = new ArrayList<>();
        for (String line : quickPromptsText().split("\\R")) {
            int bar = line.indexOf('|');
            if (bar <= 0 || bar == line.length() - 1) continue;
            String label = line.substring(0, bar).trim(), prompt = line.substring(bar + 1).trim();
            if (!label.isEmpty() && !prompt.isEmpty()) out.add(new QuickPrompt(label, prompt));
        }
        return out;
    }

    public String quickPromptsText() {
        String v = get(Keys.QUICK_PROMPTS);
        return v == null ? DEFAULT_QUICK_PROMPTS : v;
    }

    // ------------------------------------------------------------ 저장
    public void save(Map<String, String> values) {
        for (String k : values.keySet()) {
            if (!Keys.ALL.contains(k)) throw new IllegalArgumentException("알 수 없는 설정 이름: " + k);
        }
        for (Map.Entry<String, String> e : values.entrySet()) {
            store.setSetting("cfg." + e.getKey(), e.getValue() == null ? "" : e.getValue().trim());
        }
    }
}
