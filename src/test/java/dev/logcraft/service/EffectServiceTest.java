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

        EffectService.Metric h = metric("handsFree", 1L);
        // 7건 = 자동 5 + 직접 누름 1 + 빠뜨림 1. 직접 누른 것과 빠뜨린 것은 모두 실패로 센다
        assertThat(h.raw()).containsEntry("count", 5L).containsEntry("total", 7L).containsEntry("manual", 1L).containsEntry("missed", 1L)
                .containsEntry("medianSeconds", 80L).containsEntry("p90Seconds", 3600L);
        assertThat(h.value()).isEqualTo("71.4%");
        assertThat(h.basis()).isEqualTo("커밋 7 가운데 5 (가운데 값 1분 20초, 90%는 1시간 안에)");
        assertThat(metric("handsFree").raw()).as("고르지 않으면 모든 저장소").containsEntry("total", 8L);
    }

    @Test
    void 다시_분석해도_첫_기록_시각과_방법은_그대로다() {
        commit(1, T0.plusDays(1), 60, true, "DONE");
        var c = commits.find("h0");
        c.firstAuto = false;
        commits.updateAnalysis(c);
        assertThat(metric("handsFree", 1L).raw()).containsEntry("medianSeconds", 60L).containsEntry("count", 1L);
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
        assertThat(k.basis()).contains("고친 곳: 문제 0, 해결 0, 결과 1");
        assertThat(k.enough()).isFalse();
    }

    @Test
    void 쓸_수_없어_지운_초안은_실패로_세고_프롬프트_버전별로_나눈다() {
        EffectRecorder rec = new EffectRecorder(mapper);
        long good = item("결과"), bad = item("결과"), old = item("결과"), confirmed = item("결과");
        jdbc.update("UPDATE work_item SET prompt_version = 'v2' WHERE id = ?", old);
        jdbc.update("UPDATE work_item SET prompt_version = 'v3' WHERE id <> ?", old);
        for (long id : List.of(good, confirmed)) {
            items.markReviewed(id);
            items.setStatus(id, "CONFIRMED");
        }
        assertThat(metric("kept", 1L).value()).isEqualTo("100%");
        for (long id : List.of(bad, old, confirmed)) {
            rec.draftRemoved(id);      // 확정했던 것을 나중에 지운 것은 초안이 나빠서가 아니므로 남기지 않는다
            items.delete(id);
        }
        EffectService.Metric k = metric("kept", 1L);
        assertThat(k.raw()).containsEntry("count", 1L).containsEntry("total", 3L).containsEntry("removed", 2);
        assertThat(k.value()).as("나쁜 초안을 지우면 비율이 내려간다").isEqualTo("33.3%");
        assertThat(effect.report(List.of(1L), NOW).prompts()).extracting(p -> p.version() + " " + p.kept() + "/" + p.decided())
                .containsExactly("v2 0/1", "v3 1/2");
        assertThat(metric("kept", 2L).value()).isEqualTo("-");
    }

    @Test
    void 분석만_하고_확정하지_않으면_기록이_된_비율이_낮다() {
        OffsetDateTime old = NOW.minusDays(8);
        for (int i = 0; i < 4; i++) commit(1, old, 60, true, "DONE");
        commit(1, old, 60, true, "DONE");                       // h4: 기록할 것이 없다고 분석됨 → 뺌
        commit(1, old, 60, true, "SUPERSEDED");                 // squash 로 없어짐 → 뺌
        commit(1, NOW.minusDays(6), 60, true, "DONE");          // 아직 7일이 안 됨 → 확정했든 아니든 뺌
        jdbc.update("UPDATE commit_log SET resume_value = '대상 아님' WHERE hash = 'h4'");
        long done = item("결과"), draft = item("결과");
        items.setStatus(done, "CONFIRMED");
        jdbc.update("UPDATE commit_log SET work_item_id = ? WHERE hash IN ('h0', 'h6')", done);
        jdbc.update("UPDATE commit_log SET work_item_id = ? WHERE hash = 'h1'", draft);
        assertThat(metric("adopted", 1L).raw()).containsEntry("count", 1L).containsEntry("total", 4L);
        assertThat(metric("adopted", 1L).value()).isEqualTo("25%");
        assertThat(metric("adopted", 1L).basis()).as("어디서 멈췄는지").isEqualTo("7일 지난 커밋 4 가운데 1 (확인을 기다리는 초안에 1, 작업에 묶이지 않음 2, 기록할 것이 없어 뺀 커밋 1)");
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
        assertThat(metric("recovery").enough()).as("한두 번으로 말하지 않는다").isFalse();
    }

    @Test
    void 쓴_날은_분과_연_날로_센다() {
        LocalDate d = LocalDate.of(2026, 12, 1);
        for (int i = 0; i < 90; i++) mapper.addRun(d, 1, false);
        mapper.addRun(d, 0, true);
        mapper.addRun(d, 0, true);
        mapper.addRun(d.plusDays(1), 1, false);
        assertThat(metric("used").raw()).containsEntry("runningDays", 2).containsEntry("openedDays", 1).containsEntry("runningMinutes", 91L);
        assertThat(metric("used").value()).as("켜지기만 한 날은 쓴 날이 아니다").isEqualTo("1일");
        assertThat(effect.report(List.of(), NOW).since()).isEqualTo(d);
    }

    /** 순서와 두 시간(분) */
    void trial(boolean toolFirst, int commits, int manualMinutes, Integer toolMinutes) {
        jdbc.update("INSERT INTO effect_trial (repository_id, period_from, period_to, commits, tool_first, manual_start, manual_end, tool_start, tool_end) VALUES (1, '2026-12-01', '2026-12-07', ?, ?, ?, ?, ?, ?)",
                commits, toolFirst, T0, T0.plusMinutes(manualMinutes), toolMinutes == null ? null : T0.plusHours(5), toolMinutes == null ? null : T0.plusHours(5).plusMinutes(toolMinutes));
    }

    @Test
    void 정리_시간은_양쪽_순서로_두_번씩_재야_말할_수_있다() {
        trial(false, 20, 60, 12);
        trial(false, 10, 30, 6);
        trial(false, 10, 30, 6);
        trial(false, 10, 500, null);           // 끝까지 재지 않은 것은 뺀다
        assertThat(metric("time").raw()).containsEntry("trials", 3);
        assertThat(metric("time").enough()).as("손으로 먼저만 재면 logCraft 가 유리하다").isFalse();
        trial(true, 10, 15, 21);               // logCraft 를 먼저 하면 차이가 뒤집히기도 한다
        trial(true, 10, 15, 15);
        EffectService.Metric t = metric("time");   // 손 150분, logCraft 60분
        assertThat(t.value()).isEqualTo("60% 짧음");
        assertThat(t.basis()).isEqualTo("커밋 60건: 손으로 2시간 30분 → 1시간 (손으로 먼저 3번, logCraft 먼저 2번)");
        assertThat(t.enough()).isTrue();
        trial(true, 10, 0, 90);
        assertThat(metric("time").value()).isEqualTo("차이 없음");
        trial(true, 10, 0, 15);
        assertThat(metric("time").value()).isEqualTo("10% 김");
        assertThat(metric("time").enough()).as("효과가 없으면 요약에 넣지 않는다").isFalse();
    }

    @Test
    void 시간_재기는_순서를_번갈아_정하고_유리한_기간을_받지_않는다() {
        LocalDate from = LocalDate.of(2026, 12, 1), to = LocalDate.of(2026, 12, 7);
        for (int i = 0; i < 4; i++) commit(1, T0.plusDays(1), 60, true, "DONE");
        assertThatThrownBy(() -> effect.startTrial(1L, from, to)).hasMessageContaining("4건");
        commit(1, T0.plusDays(6), 60, true, "DONE");
        commit(1, T0.plusDays(8), 60, true, "DONE");   // 기간 밖
        assertThatThrownBy(() -> effect.startTrial(1L, to, from)).hasMessageContaining("늦습니다");

        long first = effect.startTrial(1L, from, to);
        assertThat(mapper.trial(first).commits).isEqualTo(5);
        assertThat(mapper.trial(first).toolFirst).isFalse();
        assertThatThrownBy(() -> effect.startTrial(1L, from, to)).hasMessageContaining("이미 재고 있는");
        assertThat(effect.nextStep(first)).contains("손으로 정리한 시간").contains("logCraft 로 정리하며");
        assertThat(mapper.trial(first).step()).isEqualTo("READY");
        effect.nextStep(first);
        jdbc.update("UPDATE effect_trial SET tool_start = DATEADD(HOUR, -5, CURRENT_TIMESTAMP)");
        assertThat(effect.nextStep(first)).contains("버렸습니다");      // 끝내는 것을 잊은 값은 쓰지 않는다
        assertThat(mapper.trial(first).step()).isEqualTo("READY");
        effect.nextStep(first);
        effect.nextStep(first);
        assertThat(mapper.trial(first).done()).isTrue();
        assertThatThrownBy(() -> effect.nextStep(first)).hasMessageContaining("이미 끝난");

        assertThatThrownBy(() -> effect.startTrial(null, to, to.plusDays(9))).hasMessageContaining("기간을 고르세요");
        for (int i = 0; i < 5; i++) commit(1, T0.plusDays(20), 60, true, "DONE");
        assertThatThrownBy(() -> effect.startTrial(null, to, to.plusDays(30))).as("이미 아는 커밋은 다시 재지 않는다").hasMessageContaining("이미 잰 기간");
        long second = effect.startTrial(1L, to.plusDays(1), to.plusDays(30));
        assertThat(mapper.trial(second).toolFirst).as("두 번째는 logCraft 먼저").isTrue();
        assertThat(mapper.trial(second).manualStart).isNull();
        assertThat(effect.nextStep(second)).contains("logCraft 로 정리한 시간").contains("손으로 정리하며");
        effect.nextStep(second);
        effect.nextStep(second);
        assertThat(mapper.trial(second).done()).isTrue();

        long done = item("결과");
        items.setStatus(done, "CONFIRMED");
        jdbc.update("UPDATE commit_log SET work_item_id = ? WHERE hash = 'h0'", done);
        assertThatThrownBy(() -> effect.startTrial(1L, from, to)).hasMessageContaining("이미 확정한 작업의 커밋이 1건");
        commit(1, T0.plusDays(2), 60, true, "DONE");
        jdbc.update("UPDATE commit_log SET summary_status = 'SUPERSEDED' WHERE hash = 'h0'");
        assertThat(mapper.confirmedIn(1L, from, to)).as("squash 로 사라진 커밋은 막지 않는다").isZero();
    }

    @Test
    void 요약_문장에는_표본이_모인_값만_들어가고_이름은_나오지_않는다() {
        mapper.addRun(LocalDate.of(2026, 12, 2), 10, true);
        for (int i = 0; i < 29; i++) commit(1, T0.plusDays(1), 60, true, "DONE");
        assertThat(effect.report(List.of(1L), NOW).line()).isEmpty();
        commit(1, T0.plusDays(1), 60, true, "DONE");
        EffectService.Report r = effect.report(List.of(1L), NOW);
        assertThat(r.line()).isEqualTo("2026-12-02 ~ 2026-12-20: 커밋을 확정 기록으로 남긴 비율 0% (0/30), 누르지 않고 분석까지 완료 100% (30/30)");
        assertThat(r.markdown()).contains("| 알아서 분석한 커밋 | 100% |").contains("(표본이 아직 적음)").doesNotContain("연결 끊김");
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
