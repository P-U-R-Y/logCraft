package dev.logcraft.service;

import dev.logcraft.domain.CommitLog;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AutoGroupingTest {

    final OffsetDateTime now = OffsetDateTime.parse("2026-12-22T15:00:00+09:00");

    static CommitLog at(OffsetDateTime t) {
        CommitLog c = new CommitLog();
        c.committedAt = t;
        return c;
    }

    @Test
    void 일하는_도중에는_묶지_않고_잠잠해지면_묶는다() {
        assertThat(AutoGrouping.ready(List.of(), now)).isFalse();
        assertThat(AutoGrouping.ready(List.of(at(now.minusHours(5)), at(now.minusMinutes(30))), now)).isFalse();
        assertThat(AutoGrouping.ready(List.of(at(now.minusHours(5)), at(now.minusMinutes(121))), now)).isTrue();
    }

    @Test
    void 많이_쌓이면_일하는_도중이라도_묶는다() {
        List<CommitLog> l = new ArrayList<>();
        for (int i = 0; i < AutoGrouping.MANY; i++) l.add(at(now.minusMinutes(i)));
        assertThat(AutoGrouping.ready(l, now)).isTrue();
    }
}
