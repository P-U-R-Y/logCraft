package dev.logcraft.service;

import dev.logcraft.domain.Activity;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityServiceTest {

    @Test
    void 기록이_없으면_한_줄도_없다() {
        assertThat(ActivityService.line(new Activity())).isEmpty();
        assertThat(ActivityService.line(null)).isEmpty();
    }

    @Test
    void 한_줄에는_숫자와_기간만_이름은_넣지_않는다() {
        Activity a = new Activity();
        a.firstCommit = OffsetDateTime.parse("2026-11-03T09:00:00+09:00");
        a.lastCommit = OffsetDateTime.parse("2026-12-21T18:00:00+09:00");
        a.repos = 3;
        a.commits = 120;
        a.analyzed = 118;
        a.workItems = 14;
        a.confirmed = 9;
        a.answered = 11;
        a.documents = 2;
        assertThat(ActivityService.line(a)).isEqualTo(
                "2026-11-03 ~ 2026-12-21, 저장소 3개의 커밋 120건을 모아 118건 분석 → 작업 14개(확정 9)로 묶고 보강 질문 11개에 답함, 문서 2건");
    }
}
