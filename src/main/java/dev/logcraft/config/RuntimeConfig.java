package dev.logcraft.config;

import dev.logcraft.mapper.UsageMapper;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 화면에서 바꾸는 설정. 화면에서 저장한 값(DB)이 있으면 그 값을, 없으면 application.yml 값을 쓴다.
 * 그래서 yml 을 고치고 다시 빌드할 필요 없이 설정 화면에서 바로 바꿀 수 있다.
 * (API 키 같은 비밀값은 여기에 두지 않고 환경 변수로만 받는다)
 */
@Component
public class RuntimeConfig {

    public static final List<String> ENGINES = List.of("claude-cli", "anthropic", "ollama", "mock");
    public static final List<String> DEFAULT_ROLES = List.of("백엔드 개발자", "데이터 엔지니어", "DevOps / 클라우드 엔지니어");

    private final AppProperties app;
    private final UsageMapper store;

    public RuntimeConfig(AppProperties app, UsageMapper store) {
        this.app = app;
        this.store = store;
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
        return or(get("commit-engine"), app.llm().commitEngine());
    }

    public String writerEngine() {
        return or(get("writer-engine"), app.llm().writerEngine());
    }

    /** 화면에서 적은 claude 경로. 비어 있으면 null (자동으로 찾기 / yml 값) */
    public String claudePath() {
        return get("claude-path");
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
        if (path == null || path.isBlank()) return;
        java.nio.file.Path p = java.nio.file.Path.of(path.trim());
        String name = p.getFileName() == null ? "" : p.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.startsWith("claude")) {
            throw new IllegalArgumentException("claude 경로는 claude.exe 또는 claude.cmd 파일을 가리켜야 합니다: " + path);
        }
        if (!java.nio.file.Files.isRegularFile(p)) {
            throw new IllegalArgumentException("파일이 없습니다: " + path + " (PowerShell에서 where.exe claude 로 확인)");
        }
    }

    public String claudeModel() {
        return or(get("claude-model"), app.llm().claudeCli().model());
    }

    public String claudeCommitModel() {
        return or(get("claude-commit-model"), app.llm().claudeCli().commitModel());
    }

    public String anthropicModel() {
        return or(get("anthropic-model"), app.llm().anthropic().model());
    }

    public String anthropicCommitModel() {
        return or(get("anthropic-commit-model"), app.llm().anthropic().commitModel());
    }

    public String ollamaBaseUrl() {
        return or(get("ollama-base-url"), app.llm().ollama().baseUrl());
    }

    public String ollamaModel() {
        return or(get("ollama-model"), app.llm().ollama().model());
    }

    // ------------------------------------------------------------ 분석
    public int batchSize() {
        try {
            String v = get("batch-size");
            return v == null ? app.analysis().batchSize() : Math.max(1, Math.min(50, Integer.parseInt(v)));
        } catch (NumberFormatException e) {
            return app.analysis().batchSize();
        }
    }

    // ------------------------------------------------------------ 내보내기
    /** 자동 내보내기. 내보내기 저장소를 정하지 않았으면 켜 두어도 하지 않는다 */
    public boolean exportEnabled() {
        if (!exportConfigured()) return false;
        String v = get("export-enabled");
        return v == null ? app.export().enabled() : Boolean.parseBoolean(v);
    }

    public boolean exportConfigured() {
        String p = exportPath();
        return p != null && !p.isBlank();
    }

    public String exportPath() {
        String yml = app.export().localPath();
        return or(get("export-path"), yml == null || yml.isBlank() ? null : yml.trim());
    }

    public boolean exportPush() {
        String v = get("export-push");
        return v == null ? app.export().push() : Boolean.parseBoolean(v);
    }

    public boolean exportLlmRewrite() {
        String v = get("export-llm-rewrite");
        return v == null ? app.export().llmRewrite() : Boolean.parseBoolean(v);
    }

    /** 하루 한 번 자동 내보내기 시각 (HH:mm) */
    public String exportTime() {
        String yml = app.export().time();
        return or(get("export-time"), yml == null || yml.isBlank() ? "23:00" : yml.trim());
    }

    // ------------------------------------------------------------ 문서
    /** 문서의 '목표 직무' 목록 (한 줄에 하나) */
    public List<String> roles() {
        String v = get("roles");
        if (v == null) return DEFAULT_ROLES;
        List<String> out = new ArrayList<>();
        for (String line : v.split("\\R")) if (!line.isBlank()) out.add(line.trim());
        return out.isEmpty() ? DEFAULT_ROLES : out;
    }

    /** 설정 화면 입력칸용 (한 줄에 하나) */
    public String rolesText() {
        return String.join("\n", roles());
    }

    // ------------------------------------------------------------ 저장
    public void save(Map<String, String> values) {
        for (Map.Entry<String, String> e : values.entrySet()) {
            store.setSetting("cfg." + e.getKey(), e.getValue() == null ? "" : e.getValue().trim());
        }
    }
}
