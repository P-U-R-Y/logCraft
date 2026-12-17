package dev.careerlog.domain;

import java.time.OffsetDateTime;

/** LLM 호출 1번의 기록 */
public class LlmCall {
    public Long id;
    public OffsetDateTime createdAt;
    public String task;
    public String engine;
    public String model;
    public boolean automatic;
    public boolean success;
    public long inputTokens;
    public long outputTokens;
    public long cacheCreationTokens;
    public long cacheReadTokens;
    public Double costUsd;
    public Long durationMs;
    public String error;

    public long totalTokens() {
        return inputTokens + outputTokens + cacheCreationTokens + cacheReadTokens;
    }
}
