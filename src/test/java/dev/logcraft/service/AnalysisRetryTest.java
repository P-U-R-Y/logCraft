package dev.logcraft.service;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Repo;
import dev.logcraft.git.GitScanner;
import dev.logcraft.llm.LlmEngine;
import dev.logcraft.llm.LlmException;
import dev.logcraft.llm.LlmNetworkException;
import dev.logcraft.llm.LlmRouter;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.RepoMapper;
import dev.logcraft.mapper.SecurityEventMapper;
import dev.logcraft.mapper.UsageMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 인터넷이 끊긴 동안 커밋한 것이 '실패'로 버려지지 않고, 돌아오면 이어서 분석되는지 */
class AnalysisRetryTest {

    static final String OFFLINE = "claude 오류: API Error: Connection error. (ENOTFOUND api.anthropic.com)";

    final CommitMapper commits = mock(CommitMapper.class);
    final dev.logcraft.mapper.EffectMapper effects = mock(dev.logcraft.mapper.EffectMapper.class);
    final UsageMapper usageStore = mock(UsageMapper.class);
    String failure = OFFLINE;
    int calls;
    String answer = "{\"summary\":\"요약\",\"type\":\"기능\",\"resume_value\":\"상\"}";
    AnalysisService analysis;

    @BeforeEach
    void setUp() throws Exception {
        LlmEngine engine = new LlmEngine() {
            @Override
            public String name() {
                return "rec";
            }

            @Override
            public String complete(LlmTask task, String system, String user) {
                calls++;
                if (failure != null) throw new LlmException(failure);
                return answer;
            }

            @Override
            public String modelLabel(LlmTask task) {
                return "rec";
            }
        };
        AppProperties app = new AppProperties(null, new AppProperties.Analysis(1000, 3, 3), null,
                new AppProperties.Llm("rec", "rec", null, null, null, null), null, null);
        RuntimeConfig cfg = new RuntimeConfig(app, usageStore, false);
        SecurityAudit audit = new SecurityAudit(mock(SecurityEventMapper.class));
        RepoMapper repos = mock(RepoMapper.class);
        Repo r = new Repo();
        r.name = "shop";
        when(repos.find(anyLong())).thenReturn(r);
        GitScanner git = mock(GitScanner.class);
        when(git.diffForAnalysis(any(), anyString())).thenReturn("+a");
        CommitLog a = commit("a1"), b = commit("b2");
        when(commits.findPending(anyInt(), anyInt())).thenReturn(List.of(a, b));
        analysis = new AnalysisService(commits, repos, git, new LlmRouter(List.of(engine), cfg, usageStore, audit),
                JsonMapper.builder().build(), app, new UsageService(usageStore), cfg, audit,
                new EffectRecorder(effects));
    }

    static CommitLog commit(String hash) {
        CommitLog c = new CommitLog();
        c.hash = hash;
        c.repositoryId = 1L;
        c.message = "m";
        c.committedAt = OffsetDateTime.now();
        return c;
    }

    @Test
    void 연결이_끊겨도_커밋을_실패로_치지_않고_기다렸다가_이어간다() {
        assertThat(analysis.processPending()).isZero();
        assertThat(calls).as("첫 실패에서 멈춘다 (나머지 커밋까지 헛되이 부르지 않는다)").isEqualTo(1);
        verify(commits, never()).markFailed(anyString(), anyString());
        verify(usageStore, never()).insert(any());                    // 하루 한도를 깎지 않는다
        assertThat(analysis.lastEngineError()).isNull();              // '설정을 고치세요'가 아니다
        assertThat(analysis.waitingForNetworkUntil()).isNotNull();

        assertThat(analysis.processPending()).isZero();
        assertThat(calls).as("기다리는 동안에는 부르지 않는다").isEqualTo(1);

        verify(effects, org.mockito.Mockito.times(1)).openOutage();

        failure = null;
        assertThat(analysis.processPending(false)).as("직접 누르면 바로 시도한다").isEqualTo(2);
        verify(effects, org.mockito.Mockito.atLeastOnce()).closeOutage(false);
        assertThat(analysis.waitingForNetworkUntil()).isNull();
        assertThat(analysis.processPending()).isEqualTo(2);
    }

    /** 라이브러리 버전만 올린 커밋을 AI 가 '대상 아님'으로 보면 보고서에서 통째로 빠진다 */
    @ParameterizedTest
    @CsvSource({"CVE-2026-134841 JDBC 드라이버 취약점 패치, 중", "드라이버 42.5.2 -> 42.7.15 (보안패치), 중", "fix vulnerabilities in deps, 중",
            "chore: 버전 1.4.2 로 올림, 대상 아님", "문구 띄어쓰기 수정, 대상 아님"})
    void 취약점_조치는_대상_아님으로_버리지_않는다(String message, String expected) {
        failure = null;
        answer = "{\"summary\":\"요약\",\"type\":\"설정\",\"resume_value\":\"대상 아님\"}";
        CommitLog c = commit("c3");
        c.message = message;
        when(commits.findPending(anyInt(), anyInt())).thenReturn(List.of(c));
        assertThat(analysis.processPending()).isEqualTo(1);
        assertThat(c.resumeValue).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"lib/driver-42.7.15.jar, 하", "gradle/wrapper/gradle-wrapper.jar, 대상 아님", "src/App.java, 대상 아님"})
    void 라이브러리_파일을_바꾼_커밋은_이유가_없어도_남긴다(String path, String expected) {
        failure = null;
        answer = "{\"summary\":\"요약\",\"type\":\"설정\",\"resume_value\":\"대상 아님\"}";
        CommitLog c = commit("c4");
        c.files = "[{\"path\":\"" + path + "\",\"insertions\":0}]";
        when(commits.findPending(anyInt(), anyInt())).thenReturn(List.of(c));
        analysis.processPending();
        assertThat(c.resumeValue).isEqualTo(expected);
    }

    @Test
    void 기다리면_풀리지_않는_오류는_예전처럼_실패로_남긴다() {
        failure = "claude 오류: Prompt is too long";
        analysis.processPending();
        verify(commits).markFailed("a1", failure);
        assertThat(analysis.waitingForNetworkUntil()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {OFFLINE, "Anthropic API 503: busy", "API Error: 529 {\"type\":\"overloaded_error\"}", "error sending request for url",
            "Anthropic API에 연결하지 못했습니다: null", "connect ETIMEDOUT 1.2.3.4:443"})
    void 기다리면_풀릴_오류(String m) {
        assertThat(LlmNetworkException.looksLike(m)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Prompt is too long", "JSON 을 찾지 못했습니다: 500자", "invalid model: x-5000", "API Error: 400 bad request"})
    void 기다려도_풀리지_않을_오류(String m) {
        assertThat(LlmNetworkException.looksLike(m)).isFalse();
    }
}
