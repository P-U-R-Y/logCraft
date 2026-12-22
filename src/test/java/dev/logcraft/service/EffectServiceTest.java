package dev.logcraft.service;

import dev.logcraft.config.LocalOffsetDateTimeTypeHandler;
import dev.logcraft.domain.WorkItem;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.EffectMapper;
import dev.logcraft.mapper.WorkItemMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 효과 숫자를 손으로 계산한 값과 비교한다 (실제 DB). 부풀릴 수 있는 경우가 빠지는지도 */
class EffectServiceTest {

    static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-01T09:00:00+09:00");
    static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-20T09:00:00+09:00");

    @TempDir Path tmp;
    JdbcTemplate jdbc;
    SqlSession session;
    EffectMapper mapper;
    WorkItemMapper items;
    CommitMapper commits;
    EffectService effect;
    int seq;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = DbLifecycleTest.ds(tmp.resolve("logcraft"));
        DbLifecycleTest.flyway(ds, null).migrate();
        jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO repository (id, name, local_path, export_name, created_at) VALUES (1, 'a', '/a', 'a', ?), (2, 'b', '/b', 'b', ?)", T0, T0);
        Configuration c = new Configuration(new Environment("t", new JdbcTransactionFactory(), ds));
        c.setMapUnderscoreToCamelCase(true);
        c.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);   // 시험이 JDBC 로 바꾼 값을 바로 본다
        c.getTypeHandlerRegistry().register(LocalOffsetDateTimeTypeHandler.class);
        for (Class<?> m : List.of(EffectMapper.class, WorkItemMapper.class, CommitMapper.class)) c.addMapper(m);
        session = new SqlSessionFactoryBuilder().build(c).openSession(true);
        mapper = session.getMapper(EffectMapper.class);
        items = session.getMapper(WorkItemMapper.class);
        commits = session.getMapper(CommitMapper.class);
        effect = new EffectService(mapper);
    }

    @AfterEach
    void tearDown() {
        session.close();
        jdbc.execute("SHUTDOWN");
    }

    void commit(int repo, OffsetDateTime created, Integer analyzedAfterSeconds, Boolean auto, String status) {
        jdbc.update("INSERT INTO commit_log (hash, repository_id, committed_at, author_email, message, summary_status, git_created_at, first_analyzed_at, first_auto) VALUES (?, ?, ?, 'e', 'm', ?, ?, ?, ?)",
                "h" + seq++, repo, created, status, created, analyzedAfterSeconds == null ? null : created.plusSeconds(analyzedAfterSeconds), auto);
    }

    EffectService.Metric metric(String key, Long... repos) {
        return effect.report(List.of(repos), NOW).metric(key);
    }

    @Test
    void 커밋_지표를_손으로_센_값과_비교한다() {
        OffsetDateTime d = T0.plusDays(1);
        for (int s : new int[]{40, 60, 80, 100, 3600}) commit(1, d, s, true, "DONE");   // 5건: 가운데 80초, 90%는 3600초
        commit(1, d, 90, false, "DONE");                                                // 직접 누름 → 6건: 40 60 80 90 100 3600, 가운데(3번째) 80초
        commit(1, d, null, null, "FAILED");                                             // 하루 넘게 분석 안 됨 = 빠뜨림
        commit(1, NOW.minusHours(1), null, null, "PENDING");                            // 진행 중: 세지 않음
        // 값을 부풀리거나 흐리는 것: 모두 빠져야 한다
        commit(1, T0.minusDays(100), 86400 * 100, true, "DONE");                        // 등록 전의 옛 커밋
        commit(1, d, null, null, "SKIPPED");                                            // 분석 대상 아님
        commit(1, d, null, null, "SUPERSEDED");                                         // 분석 전에 amend 로 없어짐
        jdbc.update("INSERT INTO commit_log (hash, repository_id, committed_at, author_email, message, summary_status, analyzed_at) VALUES ('old', 1, ?, 'e', 'm', 'DONE', ?)", d, d);  // 이 버전 전의 기록
        commit(2, d, 5, true, "DONE");                                                  // 다른 저장소

        EffectService.Metric l = metric("latency", 1L);
        assertThat(l.raw()).containsEntry("commits", 6).containsEntry("medianSeconds", 80L).containsEntry("p90Seconds", 3600L);
        assertThat(l.value()).isEqualTo("1분 20초");
        assertThat(metric("automatic", 1L).raw()).containsEntry("count", 5L).containsEntry("total", 6L);
        assertThat(metric("automatic", 1L).value()).isEqualTo("83.3%");
        assertThat(metric("complete", 1L).raw()).containsEntry("count", 6L).containsEntry("total", 7L);
        assertThat(metric("complete", 1L).value()).isEqualTo("85.7%");
        assertThat(metric("latency").raw()).as("고르지 않으면 모든 저장소").containsEntry("commits", 7);
    }

    @Test
    void 다시_분석해도_첫_기록_시각과_방법은_그대로다() {
        commit(1, T0.plusDays(1), 60, true, "DONE");
        var c = commits.find("h0");
        c.firstAuto = false;
        commits.updateAnalysis(c);
        assertThat(metric("latency", 1L).raw()).containsEntry("medianSeconds", 60L);
        assertThat(metric("automatic", 1L).raw()).containsEntry("count", 1L);
    }

    long item(String result) {
        WorkItem w = new WorkItem();
        w.repositoryId = 1L;
        w.title = "t";
        items.insert(w);
        w.problem = "문제";
        w.solution = "해결\n두 줄";
        w.result = result;
        w.techStack = "[]";
        items.updateSummary(w);
        return w.id;
    }

    @Test
    void AI_초안을_그대로_확정한_비율은_열어_본_작업만_센다() {
        long same = item("결과"), edited = item("결과"), unread = item("결과"), rewritten = item("결과"), draft = item("결과");
        for (long id : List.of(same, edited, rewritten, draft)) items.markReviewed(id);
        WorkItem w = items.find(same);
        w.solution = " 해결\r\n두 줄 ";          // 화면에서 저장하면 줄바꿈·공백만 달라진다: 고친 것이 아니다
        items.updateEditable(w);
        w = items.find(edited);
        w.result = "결과: 2.1초 → 0.4초";
        items.updateEditable(w);
        items.updateSummary(items.find(rewritten));   // 연 뒤에 AI 가 다시 썼는데 다시 열어 보지 않음
        for (long id : List.of(same, edited, unread, rewritten)) items.setStatus(id, "CONFIRMED");
        items.markReviewed(unread);                   // 확정한 뒤에 열어 본 것은 인정하지 않는다

        EffectService.Metric k = metric("kept", 1L);
        assertThat(k.raw()).containsEntry("count", 1L).containsEntry("total", 2L);
        assertThat(k.value()).isEqualTo("50%");
        assertThat(k.basis()).contains("열어 보지 않고 확정한 2개는 뺌");
        assertThat(k.enough()).isFalse();
    }

    @Test
    void 연결_끊김은_한_번에_하나로_세고_돌아온_방법을_구별한다() {
        EffectRecorder rec = new EffectRecorder(mapper);
        rec.networkBack(true);                 // 끊긴 적이 없으면 아무 일도 없다
        assertThat(metric("recovery").value()).isEqualTo("-");
        commit(1, T0.plusDays(1), null, null, "PENDING");
        commit(1, T0.plusDays(1), null, null, "PENDING");
        rec.networkLost();
        rec.networkLost();                     // 재시도가 또 실패해도 같은 끊김
        assertThat(metric("recovery").raw()).as("아직 돌아오지 않은 것은 세지 않는다").containsEntry("outages", 0);
        new EffectRecorder(mapper).networkBack(true);   // 그 사이 프로그램을 다시 켰어도 이어진다
        rec.networkLost();
        rec.networkBack(false);                // 사람이 눌러서 돌아옴
        assertThat(metric("recovery").raw()).containsEntry("outages", 2).containsEntry("automatic", 1).containsEntry("waitingCommits", 2);
        assertThat(metric("recovery").value()).isEqualTo("1 / 2번");
    }

    @Test
    void 쓴_날은_분과_연_날로_센다() {
        LocalDate d = LocalDate.of(2026, 12, 1);
        for (int i = 0; i < 90; i++) mapper.addRun(d, 1, false);
        mapper.addRun(d, 0, true);
        mapper.addRun(d, 0, true);
        mapper.addRun(d.plusDays(1), 1, false);
        assertThat(metric("used").raw()).containsEntry("days", 2).containsEntry("openedDays", 1).containsEntry("minutes", 91L);
        assertThat(effect.report(List.of(), NOW).since()).isEqualTo(d);
        assertThat(metric("used").basis()).contains("1시간 31분");
    }

    @Test
    void 비용은_엔진이_알려_준_성공한_커밋_분석만() {
        String sql = "INSERT INTO llm_usage (task, engine, success, cost_usd) VALUES (?, 'e', ?, ?)";
        jdbc.update(sql, "COMMIT_ANALYSIS", true, 0.01);
        jdbc.update(sql, "COMMIT_ANALYSIS", true, 0.02);
        jdbc.update(sql, "COMMIT_ANALYSIS", true, null);
        jdbc.update(sql, "COMMIT_ANALYSIS", false, 0.5);
        jdbc.update(sql, "DOCUMENT", true, 0.9);
        assertThat(metric("cost").value()).isEqualTo("$0.0150");
        assertThat(metric("cost").raw()).containsEntry("calls", 2);
    }

    void trial(int commits, int manualMinutes, Integer toolMinutes) {
        jdbc.update("INSERT INTO effect_trial (repository_id, period_from, period_to, commits, manual_start, manual_end, tool_start, tool_end) VALUES (1, '2026-12-01', '2026-12-07', ?, ?, ?, ?, ?)",
                commits, T0, T0.plusMinutes(manualMinutes), toolMinutes == null ? null : T0.plusHours(5), toolMinutes == null ? null : T0.plusHours(5).plusMinutes(toolMinutes));
    }

    @Test
    void 정리_시간은_끝까지_잰_쌍만_더하고_더_걸렸으면_그렇게_말한다() {
        trial(20, 60, 12);
        trial(10, 30, 6);
        trial(10, 500, null);                  // 손으로만 재고 끝나지 않은 것
        EffectService.Metric t = metric("time");
        assertThat(t.value()).isEqualTo("80% 짧음");   // 90분 → 18분
        assertThat(t.basis()).isEqualTo("2번 비교, 커밋 30건: 손으로 1시간 30분 → 18분");
        assertThat(t.enough()).isFalse();
        trial(10, 10, 82);
        assertThat(metric("time").value()).isEqualTo("차이 없음");   // 100분 → 100분
        trial(10, 0, 18);                    // 100분 → 118분
        assertThat(metric("time").value()).isEqualTo("18% 김");
        assertThat(metric("time").enough()).as("효과가 없으면 요약에 넣지 않는다").isFalse();
    }

    @Test
    void 시간_재기는_손으로_먼저_한_번에_하나만() {
        LocalDate from = LocalDate.of(2026, 12, 1), to = LocalDate.of(2026, 12, 7);
        for (int i = 0; i < 4; i++) commit(1, T0.plusDays(1), 60, true, "DONE");
        assertThatThrownBy(() -> effect.startTrial(1L, from, to)).hasMessageContaining("4건");
        commit(1, T0.plusDays(6), 60, true, "DONE");
        commit(1, T0.plusDays(8), 60, true, "DONE");   // 기간 밖
        assertThatThrownBy(() -> effect.startTrial(1L, to, from)).hasMessageContaining("늦습니다");
        long id = effect.startTrial(1L, from, to);
        assertThat(mapper.trial(id).commits).isEqualTo(5);
        assertThatThrownBy(() -> effect.startTrial(1L, from, to)).hasMessageContaining("이미 재고 있는");
        effect.nextStep(id);
        assertThat(mapper.trial(id).step()).isEqualTo("READY");
        effect.nextStep(id);
        assertThat(mapper.trial(id).step()).isEqualTo("TOOL");
        jdbc.update("UPDATE effect_trial SET tool_start = DATEADD(HOUR, -5, CURRENT_TIMESTAMP)");
        assertThat(effect.nextStep(id)).contains("버렸습니다");      // 끝내는 것을 잊은 값은 쓰지 않는다
        assertThat(mapper.trial(id).step()).isEqualTo("READY");
        effect.nextStep(id);
        effect.nextStep(id);
        assertThat(mapper.trial(id).step()).isEqualTo("DONE");
        assertThatThrownBy(() -> effect.nextStep(id)).hasMessageContaining("이미 끝난");
    }

    @Test
    void 요약_문장에는_표본이_모인_값만_들어가고_이름은_나오지_않는다() {
        mapper.addRun(LocalDate.of(2026, 12, 2), 10, true);
        for (int i = 0; i < 29; i++) commit(1, T0.plusDays(1), 60, true, "DONE");
        assertThat(effect.report(List.of(1L), NOW).line()).isEmpty();
        commit(1, T0.plusDays(1), 60, true, "DONE");
        EffectService.Report r = effect.report(List.of(1L), NOW);
        assertThat(r.line()).isEqualTo("2026-12-02 ~ 2026-12-20: 커밋 후 가운데 값 1분 만에 기록 (커밋 30건), "
                + "누르지 않고 자동 처리 100% (30/30), 빠짐없이 기록 100% (30/30)");
        assertThat(r.markdown()).contains("| 커밋에서 기록까지 | 1분 |").contains("(표본이 아직 적음)");
    }

    @Test
    void 비율은_올려_말하지_않는다() {
        assertThat(EffectService.pct(2999, 3000)).isEqualTo("99.9%");
        assertThat(EffectService.pct(1, 3)).isEqualTo("33.3%");
        assertThat(EffectService.pct(3, 3)).isEqualTo("100%");
        assertThat(EffectService.percentile(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L), 90)).isEqualTo(9);
        assertThat(List.of(59L, 60L, 95L, 660L, 3600L, 5460L, 200_000L).stream().map(EffectService::span).toList())
                .containsExactly("59초", "1분", "1분 35초", "11분", "1시간", "1시간 31분", "2일");
    }
}
