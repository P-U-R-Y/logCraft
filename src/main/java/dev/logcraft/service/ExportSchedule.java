package dev.logcraft.service;

import dev.logcraft.domain.ExportLog;
import dev.logcraft.domain.Status;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 자동 내보내기를 지금 해야 하는지. 정한 시각에 PC 가 꺼져 있었으면 다음에 켰을 때 따라잡고,
 * 실패하면 간격을 늘려 다시 시도한다. 내보내기 기록만 보고 정하므로 프로그램을 다시 켜도 같은 답이 나온다.
 */
final class ExportSchedule {

    private ExportSchedule() {}

    /**
     * @param at 매일 내보낼 시각
     * @param since 자동 내보내기를 켠(또는 저장소를 정한) 시각. 모르면 null. 켜기 전의 시각은 따라잡지 않는다
     * @param recent 최근 내보내기 기록 (최신순)
     */
    static boolean due(LocalDateTime now, LocalTime at, OffsetDateTime since, List<ExportLog> recent) {
        LocalDateTime today = now.toLocalDate().atTime(at);
        LocalDateTime due = now.isBefore(today) ? today.minusDays(1) : today;

        LocalDateTime done = since == null ? null : local(since);
        LocalDateTime lastFailure = null;
        int failures = 0;
        for (ExportLog l : recent) {
            LocalDateTime t = local(l.exportedAt);
            if (Status.Export.FAILED.equals(l.status)) {
                if (t.isBefore(due)) continue;
                failures++;
                if (lastFailure == null) lastFailure = t;
            } else {
                if (done == null || t.isAfter(done)) done = t;
                break;
            }
        }
        if (done == null ? due.isBefore(now.toLocalDate().atStartOfDay()) : !done.isBefore(due)) return false;
        return lastFailure == null || !now.isBefore(lastFailure.plusMinutes(waitMinutes(failures)));
    }

    /** 30분, 1시간, 2시간, 4시간, 그 뒤로 6시간마다 */
    static long waitMinutes(int failures) {
        return Math.min(360, 30L << Math.min(4, Math.max(0, failures - 1)));
    }

    private static LocalDateTime local(OffsetDateTime t) {
        return t.atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }
}
