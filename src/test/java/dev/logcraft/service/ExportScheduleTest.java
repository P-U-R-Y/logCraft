package dev.logcraft.service;

import dev.logcraft.domain.ExportLog;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ExportScheduleTest {

    static final LocalTime AT = LocalTime.of(23, 0);

    static LocalDateTime t(String s) {
        return LocalDateTime.parse("2026-12-" + s);
    }

    static OffsetDateTime o(String s) {
        return t(s).atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

    static ExportLog log(String at, String status) {
        ExportLog l = new ExportLog();
        l.exportedAt = o(at);
        l.status = status;
        return l;
    }

    static boolean due(String now, String since, ExportLog... recent) {
        return ExportSchedule.due(t(now), AT, since == null ? null : o(since), List.of(recent));
    }

    @Test
    void 정한_시각이_되면_하루_한_번() {
        ExportLog yesterday = log("21T23:01", "PUSHED");
        assertThat(due("22T22:59", null, yesterday)).isFalse();
        assertThat(due("22T23:00", null, yesterday)).isTrue();
        assertThat(due("22T23:30", null, log("22T23:01", "NO_CHANGE"), yesterday)).isFalse();
        // 낮에 직접 내보냈어도 저녁 것은 그대로 한다 (그 사이에 바뀐 것이 있을 수 있다)
        assertThat(due("22T23:00", null, log("22T10:00", "PUSHED"))).isTrue();
    }

    @Test
    void 꺼져_있어서_놓친_것은_다음에_켰을_때_한다() {
        assertThat(due("22T09:00", null, log("20T23:01", "PUSHED"))).isTrue();
        assertThat(due("22T09:05", null, log("22T09:01", "PUSHED"), log("20T23:01", "PUSHED"))).isFalse();
    }

    @Test
    void 방금_켰으면_어젯밤_것을_따라잡지_않는다() {
        assertThat(due("22T10:00", "22T09:59")).isFalse();
        assertThat(due("22T10:00", "22T09:59", log("10T23:01", "PUSHED"))).isFalse();
        assertThat(due("22T23:00", "22T09:59")).isTrue();
        assertThat(due("23T09:00", "22T09:59")).isTrue();        // 켠 날 밤을 놓쳤으면 다음 날 아침에
        assertThat(due("22T10:00", null)).isFalse();             // 한 번도 안 했고 언제 켰는지도 모르면 오늘 시각부터
        assertThat(due("22T23:10", null)).isTrue();
    }

    @Test
    void 실패하면_간격을_늘려_다시_시도한다() {
        ExportLog ok = log("21T23:01", "PUSHED"), f1 = log("22T23:01", "FAILED"), f2 = log("22T23:32", "FAILED");
        assertThat(due("22T23:20", null, f1, ok)).isFalse();
        assertThat(due("22T23:31", null, f1, ok)).isTrue();
        assertThat(due("23T00:20", null, f2, f1, ok)).isFalse();
        assertThat(due("23T00:32", null, f2, f1, ok)).isTrue();   // 날짜가 바뀌어도 이어서
        // 다음 날 새 시각에는 어제 실패를 세지 않는다
        assertThat(due("23T23:00", null, log("23T22:50", "FAILED"), f2, f1, ok)).isTrue();
        assertThat(List.of(1, 2, 3, 4, 5, 9).stream().map(ExportSchedule::waitMinutes).toList()).containsExactly(30L, 60L, 120L, 240L, 360L, 360L);
    }
}
