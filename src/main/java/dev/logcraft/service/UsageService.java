package dev.logcraft.service;

import dev.logcraft.domain.LlmCall;
import dev.logcraft.mapper.UsageMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 이 프로그램이 쓴 LLM 사용량 집계와 자동 분석 한도.
 * Claude 구독의 5시간·주간 한도는 Claude 채팅·Claude Code와 함께 쓰므로,
 * 과거 커밋을 몰아서 분석하다가 업무용 사용량을 다 쓰지 않게 막는다.
 * 한도는 자동(스케줄러·훅) 분석에만 걸고, 직접 누른 작업(문서·비서·지금 분석)은 막지 않는다.
 */
@Service
public class UsageService {

    private static final Logger log = LoggerFactory.getLogger(UsageService.class);
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    public static final String DAILY_AUTO_LIMIT = "daily_auto_limit";
    public static final String QUIET_START = "quiet_start";
    public static final String QUIET_END = "quiet_end";
    public static final String LIMIT_PAUSE_MINUTES = "limit_pause_minutes";
    public static final String MANUAL_PAUSE = "auto_paused";
    /** 사용량 한도로 멈춘 시각 (다시 켜도 유지해야 같은 한도에 또 부딪히지 않는다) */
    public static final String RATE_LIMIT_UNTIL = "rate_limit_until";

    private final UsageMapper mapper;

    public UsageService(UsageMapper mapper) {
        this.mapper = mapper;
    }

    // ------------------------------------------------------------- 설정
    public record Settings(int dailyAutoLimit, String quietStart, String quietEnd, int limitPauseMinutes) {}

    public Settings settings() {
        return new Settings(
                intSetting(DAILY_AUTO_LIMIT, 100),
                strSetting(QUIET_START, ""),
                strSetting(QUIET_END, ""),
                intSetting(LIMIT_PAUSE_MINUTES, 60));
    }

    public void save(int dailyAutoLimit, String quietStart, String quietEnd, int limitPauseMinutes) {
        if (dailyAutoLimit < 0) throw new IllegalArgumentException("하루 한도는 0 이상이어야 합니다 (0 = 제한 없음)");
        if (limitPauseMinutes < 5) throw new IllegalArgumentException("한도에 걸렸을 때 쉬는 시간은 5분 이상이어야 합니다");
        parseTime(quietStart);
        parseTime(quietEnd);
        mapper.setSetting(DAILY_AUTO_LIMIT, String.valueOf(dailyAutoLimit));
        mapper.setSetting(QUIET_START, quietStart == null ? "" : quietStart.trim());
        mapper.setSetting(QUIET_END, quietEnd == null ? "" : quietEnd.trim());
        mapper.setSetting(LIMIT_PAUSE_MINUTES, String.valueOf(limitPauseMinutes));
    }

    // ------------------------------------------------------------- 한도
    /**
     * 사용자가 '오늘은 쉬기'를 눌렀는지. 프로그램을 다시 켜도 유지하지만 다음 날 0시에 저절로 풀린다:
     * 풀릴 때까지 기억해야 하는 일시정지는 잊기 쉽고, 잊으면 기록이 쌓이지 않는다.
     */
    public boolean isManuallyPaused() {
        String v = mapper.getSetting(MANUAL_PAUSE);
        if (v == null || v.isBlank() || "false".equals(v)) return false;
        if ("true".equals(v)) {   // 1.12 까지의 끝이 없는 일시정지: 오늘까지만
            mapper.setSetting(MANUAL_PAUSE, LocalDate.now().plusDays(1).toString());
            return true;
        }
        try {
            return LocalDate.now().isBefore(LocalDate.parse(v));
        } catch (DateTimeException e) {
            return false;
        }
    }

    public void setManualPause(boolean paused) {
        mapper.setSetting(MANUAL_PAUSE, paused ? LocalDate.now().plusDays(1).toString() : "false");
        log.info(paused ? "자동 분석을 오늘 하루 쉽니다 (내일 0시에 다시 시작)" : "자동 분석을 다시 시작합니다");
    }

    /** 자동 분석을 지금 돌리면 안 되는 이유. 돌려도 되면 null */
    public String automaticBlockedReason() {
        if (isManuallyPaused()) {
            return "오늘은 쉬도록 해 두었습니다. 내일 0시에 알아서 다시 시작합니다";
        }
        OffsetDateTime until = pausedUntil();
        if (until != null) {
            return "Claude 사용량 한도에 걸려 " + until.atZoneSameInstant(ZoneId.systemDefault()).format(HM) + "까지 자동 분석을 멈췄습니다";
        }
        Settings s = settings();
        LocalTime qs = parseTime(s.quietStart()), qe = parseTime(s.quietEnd());
        if (qs != null && qe != null && inWindow(LocalTime.now(), qs, qe)) {
            return "자동 분석을 쉬는 시간입니다 (" + s.quietStart() + "~" + s.quietEnd() + "). 이 시간에는 업무용으로 Claude 사용량을 남겨 둡니다";
        }
        if (s.dailyAutoLimit() > 0) {
            int used = automaticCallsToday();
            if (used >= s.dailyAutoLimit()) {
                return "오늘 자동 분석 한도(" + s.dailyAutoLimit() + "회)를 다 썼습니다. 내일 0시에 다시 시작합니다";
            }
        }
        return null;
    }

    /** LLM 을 한 번이라도 제대로 불렀는지 (시작하기 안내용) */
    public boolean hasSuccessfulCall() {
        return mapper.anySuccess();
    }

    public int automaticCallsToday() {
        return mapper.automaticCallsSince(startOfToday());
    }

    public void onRateLimit(String message) {
        int minutes = settings().limitPauseMinutes();
        mapper.setSetting(RATE_LIMIT_UNTIL, OffsetDateTime.now().plusMinutes(minutes).toString());
        log.warn("Claude 사용량 한도: {}분 동안 자동 분석을 멈춥니다 ({})", minutes, message);
    }

    public OffsetDateTime pausedUntil() {
        String v = mapper.getSetting(RATE_LIMIT_UNTIL);
        if (v == null || v.isBlank()) return null;
        try {
            OffsetDateTime t = OffsetDateTime.parse(v.trim());
            return OffsetDateTime.now().isBefore(t) ? t : null;
        } catch (Exception e) {
            return null;
        }
    }

    public void resume() {
        mapper.setSetting(RATE_LIMIT_UNTIL, "");
    }

    // ------------------------------------------------------------- 집계
    public record Totals(int calls, int failures, long input, long output, long cacheCreation, long cacheRead,
                         double costUsd, long durationMs) {
        public long tokens() {
            return input + output + cacheCreation + cacheRead;
        }

        public long avgDurationMs() {
            return calls == 0 ? 0 : durationMs / calls;
        }
    }

    public record Day(LocalDate date, Totals totals, int automatic) {}

    public record Report(Totals today, Totals last5h, Totals last7d, Map<String, Totals> byTask,
                         List<Day> days, int automaticToday, Settings settings,
                         String blockedReason, long maxDayTokens, int maxDayCalls) {}

    public Report report() {
        OffsetDateTime now = OffsetDateTime.now();
        List<LlmCall> rows = mapper.since(now.minusDays(14));
        OffsetDateTime today = startOfToday();
        Totals t = sum(rows.stream().filter(r -> !r.createdAt.isBefore(today)).toList());
        Totals h5 = sum(rows.stream().filter(r -> r.createdAt.isAfter(now.minusHours(5))).toList());
        List<LlmCall> week = rows.stream().filter(r -> r.createdAt.isAfter(now.minusDays(7))).toList();
        Totals w = sum(week);

        Map<String, List<LlmCall>> grouped = new TreeMap<>();
        for (LlmCall r : week) grouped.computeIfAbsent(r.task, k -> new ArrayList<>()).add(r);
        Map<String, Totals> byTask = new LinkedHashMap<>();
        grouped.entrySet().stream()
                .sorted((a, b) -> Long.compare(sum(b.getValue()).tokens(), sum(a.getValue()).tokens()))
                .forEach(e -> byTask.put(e.getKey(), sum(e.getValue())));

        ZoneId zone = ZoneId.systemDefault();
        List<Day> days = new ArrayList<>();
        long maxTokens = 0;
        int maxCalls = 0;
        for (int i = 13; i >= 0; i--) {
            LocalDate d = LocalDate.now(zone).minusDays(i);
            List<LlmCall> dayRows = rows.stream()
                    .filter(r -> r.createdAt.atZoneSameInstant(zone).toLocalDate().equals(d)).toList();
            Totals dt = sum(dayRows);
            int auto = (int) dayRows.stream().filter(r -> r.automatic).count();
            days.add(new Day(d, dt, auto));
            maxTokens = Math.max(maxTokens, dt.tokens());
            maxCalls = Math.max(maxCalls, dt.calls());
        }
        return new Report(t, h5, w, byTask, days, automaticCallsToday(), settings(),
                automaticBlockedReason(), maxTokens, maxCalls);
    }

    /** 최근 호출 기록 (최신순) */
    public List<LlmCall> recent(int limit, int offset) {
        return mapper.recent(limit, offset);
    }

    public long countCalls() {
        return mapper.count();
    }

    static Totals sum(List<LlmCall> rows) {
        int calls = 0, fails = 0;
        long in = 0, out = 0, cc = 0, cr = 0, dur = 0;
        double cost = 0;
        for (LlmCall r : rows) {
            calls++;
            if (!r.success) fails++;
            in += r.inputTokens;
            out += r.outputTokens;
            cc += r.cacheCreationTokens;
            cr += r.cacheReadTokens;
            if (r.costUsd != null) cost += r.costUsd;
            if (r.durationMs != null) dur += r.durationMs;
        }
        return new Totals(calls, fails, in, out, cc, cr, cost, dur);
    }

    // ------------------------------------------------------------- 내부
    private static OffsetDateTime startOfToday() {
        return LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
    }

    /** 시작~끝 사이인지. 22:00~07:00 처럼 자정을 넘는 구간도 처리 */
    static boolean inWindow(LocalTime t, LocalTime start, LocalTime end) {
        if (start.equals(end)) return false;
        return start.isBefore(end) ? !t.isBefore(start) && t.isBefore(end) : !t.isBefore(start) || t.isBefore(end);
    }

    private static LocalTime parseTime(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalTime.parse(s.trim().length() == 4 ? "0" + s.trim() : s.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("시간 형식은 09:00 처럼 적어 주세요: " + s);
        }
    }

    private int intSetting(String name, int def) {
        try {
            String v = mapper.getSetting(name);
            return v == null || v.isBlank() ? def : Integer.parseInt(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private String strSetting(String name, String def) {
        String v = mapper.getSetting(name);
        return v == null ? def : v;
    }
}
