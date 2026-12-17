package dev.logcraft.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public record AppProperties(Scan scan, Analysis analysis, Diff diff, Llm llm, Export export, Hook hook) {

    public record Scan(long intervalMs, boolean scanOnStartup) {}

    public record Analysis(long intervalMs, int batchSize, int maxRetry) {}

    public record Diff(int maxTotalChars, int maxFileChars, List<String> excludePatterns) {}

    public record Llm(String commitEngine, String writerEngine, ClaudeCli claudeCli, CodexCli codexCli, Anthropic anthropic, Ollama ollama) {}

    public record ClaudeCli(String path, String model, String commitModel, int timeoutSeconds) {}

    public record CodexCli(String path, String model, int timeoutSeconds) {}

    public record Anthropic(String apiKey, String baseUrl, String model, String commitModel, int maxTokens) {}

    public record Ollama(String baseUrl, String model, int timeoutSeconds) {}

    public record Export(boolean enabled, String localPath, String time, boolean push, boolean llmRewrite) {}

    public record Hook(String serverUrl) {}
}
