package dev.logcraft.service;

import dev.logcraft.config.AppHome;
import dev.logcraft.config.DataFolderGuard;
import dev.logcraft.config.H2VersionGuard;
import dev.logcraft.domain.SecurityEvent;
import dev.logcraft.mapper.SecurityEventMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 보안 기록. 막은 요청, LLM 에 보내기 전 가린 비밀값, 정제 실패로 멈춘 내보내기, 데이터 폴더 권한 변경 등을 남긴다.
 * <ul>
 *   <li>저장: 하루·종류마다 한 줄(건수, 마지막 시각, 마지막 한 건 요약). 요청이 쏟아져도 표가 커지지 않고, 180일 지나면 지운다</li>
 *   <li>DB 쓰기는 모아서 30초마다 (요청마다 DB 에 쓰면 차단 요청이 많을 때 그 자체가 부담이 된다). 끌 때도 남은 것을 쓴다</li>
 *   <li>로그: 'dev.logcraft.security' 로 종류마다 1분에 한 줄까지. 같은 1분의 나머지는 다음 줄에 건수로 붙인다</li>
 *   <li>요약에 들어가는 값(Host, Origin, 경로)은 밖에서 온 값이라 줄바꿈·제어 문자를 지우고 줄인다 (로그 위조 방지).
 *       비밀값이나 원문은 넣지 않는다</li>
 * </ul>
 */
@Service
public class SecurityAudit {

    private static final Logger log = LoggerFactory.getLogger("dev.logcraft.security");
    static final int KEEP_DAYS = 180;
    static final int DETAIL_MAX = 160;

    public enum Kind {
        HOST_REJECTED("다른 주소로 온 요청 차단", "주소창이 이 PC 주소가 아닌 요청. 다른 도메인을 이 PC 로 돌려 데이터를 읽으려는 시도(DNS 리바인딩)일 수 있습니다", true),
        CROSS_SITE_REJECTED("다른 사이트의 변경 요청 차단", "다른 웹사이트가 몰래 보낸 저장·삭제 요청(CSRF)", true),
        TOKEN_REJECTED("틀린 접근 토큰", "토큰이 맞지 않는 요청. 토큰 파일을 바꾼 뒤 예전 쿠키·훅이면 괜찮지만, 아니면 누군가 열어 보려 한 것일 수 있습니다", true),
        TOKEN_MISSING("토큰 없이 온 요청", "처음 쓰는 브라우저이거나, 이 PC 의 다른 사용자가 열어 보려 한 요청", false),
        SECRET_REDACTED("LLM 에 보내기 전 비밀값 가림", "커밋·답·메모·질문에 있던 키·토큰·비밀번호·개인정보 형태의 값. 커밋에 비밀값이 들어갔는지 확인해 보세요", false),
        EXPORT_STOPPED("정제 실패로 내보내기 멈춤", "정제 규칙을 적용하지 못해 아무것도 올리지 않았습니다", true),
        DATA_FOLDER_TIGHTENED("데이터 폴더 권한 좁힘", "다른 사용자에게 열려 있던 데이터 폴더를 본인만 열 수 있게 바꿨습니다", false),
        DATA_FOLDER_EXPOSED("데이터 폴더 주의", "다른 사용자가 열 수 있거나 클라우드 동기화 폴더 안에 있습니다", true),
        DB_VERSION_COPY("DB 버전 변경 전 원본 복사", "DB 엔진 버전이 바뀌어 열기 전에 원본을 복사했습니다", false);

        public final String label;
        public final String help;
        /** 사용자가 확인해야 하는 일인지 (화면에서 강조) */
        public final boolean attention;

        Kind(String label, String help, boolean attention) {
            this.label = label;
            this.help = help;
            this.attention = attention;
        }
    }

    /** 화면용: 기간 안의 종류별 합계 */
    public record Summary(Kind kind, long count, OffsetDateTime lastAt, String lastDetail) {}

    private record Key(LocalDate day, Kind kind) {}

    private static final class Pending {
        long count;
        OffsetDateTime lastAt;
        String lastDetail;
    }

    private static final class LogGate {
        long lastLoggedMillis;
        long suppressed;
    }

    private final SecurityEventMapper events;
    private final Clock clock;
    private final Map<Key, Pending> pending = new LinkedHashMap<>();
    private final Map<Kind, LogGate> gates = new EnumMap<>(Kind.class);
    private final Map<Kind, Long> sinceStart = new ConcurrentHashMap<>();

    @Autowired
    public SecurityAudit(SecurityEventMapper events) {
        this(events, Clock.systemDefaultZone());
    }

    SecurityAudit(SecurityEventMapper events, Clock clock) {
        this.events = events;
        this.clock = clock;
    }

    public void record(Kind kind, String detail) {
        record(kind, 1, detail);
    }

    /** n 건을 한 번에 (예: 커밋 하나에서 비밀값 3개를 가림) */
    public void record(Kind kind, long n, String detail) {
        if (n <= 0) return;
        String d = clean(detail);
        OffsetDateTime now = OffsetDateTime.now(clock);
        synchronized (this) {
            Pending p = pending.computeIfAbsent(new Key(now.toLocalDate(), kind), k -> new Pending());
            p.count += n;
            p.lastAt = now;
            p.lastDetail = d;
        }
        sinceStart.merge(kind, n, Long::sum);
        logLimited(kind, n, d, now);
    }

    private void logLimited(Kind kind, long n, String d, OffsetDateTime now) {
        long ms = now.toInstant().toEpochMilli();
        long extra;
        synchronized (gates) {
            LogGate g = gates.computeIfAbsent(kind, k -> new LogGate());
            if (g.lastLoggedMillis != 0 && ms - g.lastLoggedMillis < 60_000) {
                g.suppressed += n;
                return;
            }
            extra = g.suppressed;
            g.suppressed = 0;
            g.lastLoggedMillis = ms;
        }
        String more = extra > 0 ? " (지난 1분 동안 같은 일 " + extra + "건 더)" : "";
        String count = n > 1 ? " " + n + "건" : "";
        if (kind.attention) log.warn("[보안] {}{}: {}{}", kind.label, count, d, more);
        else log.info("[보안] {}{}: {}{}", kind.label, count, d, more);
    }

    /** 모아 둔 기록을 DB 에 쓴다 */
    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    @PreDestroy
    public void flush() {
        Map<Key, Pending> batch;
        synchronized (this) {
            if (pending.isEmpty()) return;
            batch = new LinkedHashMap<>(pending);
            pending.clear();
        }
        for (Map.Entry<Key, Pending> e : batch.entrySet()) {
            Key k = e.getKey();
            Pending p = e.getValue();
            try {
                if (events.add(k.day(), k.kind().name(), p.count, p.lastAt, p.lastDetail) == 0) {
                    events.insert(k.day(), k.kind().name(), p.count, p.lastAt, p.lastDetail);
                }
            } catch (RuntimeException ex) {
                // 기록을 못 남겨도 프로그램은 계속 (로그에는 이미 남았다)
                log.warn("보안 기록을 DB 에 쓰지 못했습니다: {}", ex.toString());
            }
        }
    }

    /** 최근 days 일의 종류별 합계 (아직 DB 에 쓰지 않은 것까지). 건수가 많은 순 */
    public List<Summary> recent(int days) {
        flush();
        LocalDate since = LocalDate.now(clock).minusDays(days - 1L);
        Map<Kind, Summary> by = new EnumMap<>(Kind.class);
        for (SecurityEvent ev : events.since(since)) {
            Kind kind;
            try {
                kind = Kind.valueOf(ev.kind);
            } catch (IllegalArgumentException unknown) {
                continue; // 다른 버전이 남긴 종류
            }
            Summary s = by.get(kind);
            boolean newer = s == null || (ev.lastAt != null && (s.lastAt() == null || ev.lastAt.isAfter(s.lastAt())));
            by.put(kind, new Summary(kind, (s == null ? 0 : s.count()) + ev.eventCount,
                    newer ? ev.lastAt : s.lastAt(), newer ? ev.lastDetail : s.lastDetail()));
        }
        List<Summary> out = new ArrayList<>(by.values());
        out.sort((a, b) -> Long.compare(b.count(), a.count()));
        return out;
    }

    /** 이번 실행에서 생긴 건수 (테스트·화면용) */
    public long sinceStart(Kind kind) {
        return sinceStart.getOrDefault(kind, 0L);
    }

    /**
     * 시작할 때: 오래된 기록을 지우고, DB 를 열기 전에 일어난 일(데이터 폴더 권한, DB 버전 복사)을 남긴다.
     * 그 일들은 로그 파일 설정 전에 일어나 콘솔에만 찍히므로, 여기서 다시 남겨야 로그 파일과 화면에 보인다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            events.deleteBefore(LocalDate.now(clock).minusDays(KEEP_DAYS));
        } catch (RuntimeException e) {
            log.warn("오래된 보안 기록을 지우지 못했습니다: {}", e.toString());
        }
        startupEvents(AppHome.report(), AppHome.h2Result());
    }

    void startupEvents(DataFolderGuard.Report r, H2VersionGuard.Result h2) {
        if (r != null) {
            switch (r.access()) {
                case TIGHTENED -> record(Kind.DATA_FOLDER_TIGHTENED, r.home() + " (전에 열려 있던 대상: " + r.detail() + ")");
                case OPEN -> record(Kind.DATA_FOLDER_EXPOSED, r.home() + " — 열 수 있는 대상: " + String.join(", ", r.others()));
                default -> { }
            }
            if (r.sync() != null) record(Kind.DATA_FOLDER_EXPOSED, r.home() + " — " + r.sync() + " 동기화 폴더 안");
        }
        if (h2 != null && h2.copiedTo() != null) {
            record(Kind.DB_VERSION_COPY, "H2 " + h2.previous() + " → " + h2.current() + ", 원본: " + h2.copiedTo());
        }
    }

    /** 밖에서 온 값(헤더·경로)을 로그·화면에 넣을 수 있게: 줄바꿈·제어 문자를 지우고 줄인다 */
    static String clean(String s) {
        if (s == null) return "";
        String t = s.replaceAll("[\\p{Cntrl}\\u2028\\u2029\\u0085]", " ").replaceAll("\\s+", " ").strip();
        return t.length() > DETAIL_MAX ? t.substring(0, DETAIL_MAX) + "…" : t;
    }
}
