package dev.logcraft.service;

import dev.logcraft.domain.Activity;
import dev.logcraft.mapper.ActivityMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * 활용 요약: 이 프로그램으로 모으고 정리한 양을 기간별로. 숫자는 DB 에 이미 있는 기록을 세기만 한다
 * (따로 모으거나 밖으로 보내지 않는다). 걸린 시간처럼 기록에 없는 값은 만들지 않는다.
 */
@Service
public class ActivityService {

    public record Summary(Activity recent, Activity all, int recentDays, String line) {}

    static final int RECENT_DAYS = 30;
    private static final OffsetDateTime BEGINNING = OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final ActivityMapper mapper;
    private final Clock clock;

    @Autowired
    public ActivityService(ActivityMapper mapper) {
        this(mapper, Clock.systemDefaultZone());
    }

    ActivityService(ActivityMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    public Summary summary() {
        Activity all = mapper.since(BEGINNING);
        Activity recent = mapper.since(OffsetDateTime.now(clock).minusDays(RECENT_DAYS));
        return new Summary(recent, all, RECENT_DAYS, line(all));
    }

    /** 복사해 쓰는 한 줄 (전체 기간). 저장소·고객사 이름은 넣지 않는다 */
    static String line(Activity a) {
        if (a == null || a.commits == 0) return "";
        String period = a.firstCommit == null ? "" : a.firstCommit.format(DAY) + " ~ " + a.lastCommit.format(DAY) + ", ";
        return period + "저장소 " + a.repos + "개의 커밋 " + a.commits + "건을 모아 " + a.analyzed + "건 분석 → 작업 "
                + a.workItems + "개(확정 " + a.confirmed + ")로 묶고 보강 질문 " + a.answered + "개에 답함, 문서 " + a.documents + "건";
    }
}
