package dev.logcraft.service;

import dev.logcraft.config.DataFolderGuard;
import dev.logcraft.config.H2VersionGuard;
import dev.logcraft.domain.SecurityEvent;
import dev.logcraft.mapper.SecurityEventMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SecurityAuditTest {

    final Clock clock = Clock.fixed(Instant.parse("2026-12-21T08:00:00Z"), ZoneId.of("Asia/Seoul"));
    final SecurityEventMapper mapper = mock(SecurityEventMapper.class);
    final SecurityAudit audit = new SecurityAudit(mapper, clock);

    @Test
    void 밖에서_온_값의_줄바꿈과_제어_문자를_지우고_줄인다() {
        // 줄바꿈을 넣어 가짜 로그 줄을 만드는 시도 (로그 위조)
        String forged = "POST /settings (Origin=http://evil.example\r\n2026-12-21 INFO 관리자 로그인 성공)";
        String c = SecurityAudit.clean(forged);
        assertThat(c).doesNotContain("\r", "\n").contains("evil.example", "관리자 로그인 성공");
        assertThat(SecurityAudit.clean("x".repeat(500))).hasSize(SecurityAudit.DETAIL_MAX + 1).endsWith("…");
        assertThat(SecurityAudit.clean(null)).isEmpty();
    }

    @Test
    void 요청마다_DB_에_쓰지_않고_하루_종류별로_모아_쓴다() {
        for (int i = 0; i < 1000; i++) audit.record(SecurityAudit.Kind.CROSS_SITE_REJECTED, "POST /x (Origin=http://evil" + i + ")");
        audit.record(SecurityAudit.Kind.HOST_REJECTED, "GET / (Host=evil.example)");
        verify(mapper, never()).add(any(), anyString(), anyLong(), any(), anyString());

        when(mapper.add(any(), anyString(), anyLong(), any(), anyString())).thenReturn(0);   // 오늘 첫 기록
        audit.flush();
        LocalDate today = LocalDate.of(2026, 12, 21);
        verify(mapper).insert(eq(today), eq("CROSS_SITE_REJECTED"), eq(1000L), any(), eq("POST /x (Origin=http://evil999)"));
        verify(mapper).insert(eq(today), eq("HOST_REJECTED"), eq(1L), any(), anyString());

        audit.flush();   // 쓸 것이 없으면 아무것도 안 함
        verify(mapper, times(2)).add(any(), anyString(), anyLong(), any(), anyString());
        assertThat(audit.sinceStart(SecurityAudit.Kind.CROSS_SITE_REJECTED)).isEqualTo(1000);
    }

    @Test
    void 화면에는_종류별_합계와_가장_최근_한_건() {
        SecurityEvent older = ev(LocalDate.of(2026, 12, 20), "SECRET_REDACTED", 3, "2026-12-20T10:00:00+09:00", "shop 커밋 aaa (3개)");
        SecurityEvent newer = ev(LocalDate.of(2026, 12, 21), "SECRET_REDACTED", 2, "2026-12-21T09:00:00+09:00", "shop 커밋 bbb (2개)");
        SecurityEvent unknown = ev(LocalDate.of(2026, 12, 21), "SOMETHING_FROM_NEWER_VERSION", 9, "2026-12-21T09:00:00+09:00", "?");
        SecurityEvent host = ev(LocalDate.of(2026, 12, 21), "HOST_REJECTED", 7, "2026-12-21T08:00:00+09:00", "GET /");
        when(mapper.since(LocalDate.of(2026, 11, 22))).thenReturn(new ArrayList<>(List.of(newer, older, unknown, host)));

        List<SecurityAudit.Summary> s = audit.recent(30);
        assertThat(s).extracting(SecurityAudit.Summary::kind).containsExactly(SecurityAudit.Kind.HOST_REJECTED, SecurityAudit.Kind.SECRET_REDACTED);
        assertThat(s.get(1).count()).isEqualTo(5);
        assertThat(s.get(1).lastDetail()).isEqualTo("shop 커밋 bbb (2개)");
    }

    @Test
    void DB_를_열기_전에_일어난_일을_시작한_뒤에_남긴다() {
        Path home = Path.of("data");
        audit.startupEvents(new DataFolderGuard.Report(home, DataFolderGuard.Access.TIGHTENED, List.of(), null, "Users"),
                new H2VersionGuard.Result("2.3.232", "2.4.240", home.resolve("backup")));
        audit.startupEvents(new DataFolderGuard.Report(home, DataFolderGuard.Access.OPEN, List.of("Everyone"), "OneDrive", ""), null);
        audit.startupEvents(new DataFolderGuard.Report(home, DataFolderGuard.Access.PRIVATE, List.of(), null, ""),
                new H2VersionGuard.Result("2.3.232", "2.3.232", null));
        assertThat(audit.sinceStart(SecurityAudit.Kind.DATA_FOLDER_TIGHTENED)).isEqualTo(1);
        assertThat(audit.sinceStart(SecurityAudit.Kind.DB_VERSION_COPY)).isEqualTo(1);
        assertThat(audit.sinceStart(SecurityAudit.Kind.DATA_FOLDER_EXPOSED)).isEqualTo(2);   // 권한 + 동기화
    }

    @Test
    void DB_에_쓰지_못해도_멈추지_않는다() {
        when(mapper.add(any(), anyString(), anyLong(), any(), anyString())).thenThrow(new IllegalStateException("db down"));
        audit.record(SecurityAudit.Kind.HOST_REJECTED, "GET /");
        audit.flush();
        audit.record(SecurityAudit.Kind.HOST_REJECTED, "GET /");
        assertThat(audit.sinceStart(SecurityAudit.Kind.HOST_REJECTED)).isEqualTo(2);
    }

    static SecurityEvent ev(LocalDate day, String kind, long n, String at, String detail) {
        SecurityEvent e = new SecurityEvent();
        e.eventDay = day;
        e.kind = kind;
        e.eventCount = n;
        e.lastAt = OffsetDateTime.parse(at);
        e.lastDetail = detail;
        return e;
    }
}
