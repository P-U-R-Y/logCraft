package dev.logcraft.service;

import dev.logcraft.domain.EffectTrial;
import dev.logcraft.mapper.EffectMapper;
import dev.logcraft.support.NotFoundException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 효과: 이 프로그램이 실제로 해낸 것을 숫자로. 세 가지를 지킨다.
 * <ol>
 *   <li>기록한 사실만 센다. 재지 않은 것(전체 절약 시간 등)은 추정해서 만들지 않는다</li>
 *   <li>값마다 분모와 표본 수를 함께 보여 준다. 표본이 적으면 '아직 적음'이라고 하고 요약 문장에 넣지 않는다</li>
 *   <li>값을 부풀리는 경우를 뺀다: 등록 전의 옛 커밋, 열어 보지 않고 확정한 작업</li>
 * </ol>
 */
@Service
public class EffectService {

    static final int MIN_COMMITS = 30, MIN_ITEMS = 10, MIN_TRIALS = 3, MIN_DAYS = 7;
    /** 한 번에 재는 최소 커밋 수, 자리를 비운 것으로 보는 시간 */
    static final int MIN_TRIAL_COMMITS = 5;
    static final Duration MAX_TRIAL = Duration.ofHours(4);
    /** 아직 분석하지 않았어도 이 시간 안에는 '빠뜨린 것'이 아니라 진행 중으로 본다 */
    static final Duration GRACE = Duration.ofDays(1);

    private final EffectMapper mapper;

    public EffectService(EffectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * @param value 보여 줄 값 (잴 것이 없으면 "-")
     * @param basis 분모와 표본
     * @param how 재는 방법과 뺀 것
     * @param enough 말할 수 있을 만큼 모였는지
     * @param phrase 요약 문장에 넣을 말
     * @param raw 계산에 쓴 숫자 그대로 (내려받기용)
     */
    public record Metric(String key, String label, String value, String basis, String how, boolean enough, String phrase, Map<String, Object> raw) {}

    public record Report(LocalDate since, LocalDate today, List<Metric> metrics, List<EffectTrial> trials, String line, String markdown) {
        public Metric metric(String key) {
            return metrics.stream().filter(m -> m.key().equals(key)).findFirst().orElseThrow();
        }
    }

    public Report report(List<Long> repos) {
        return report(repos, OffsetDateTime.now());
    }

    Report report(List<Long> repos, OffsetDateTime now) {
        List<EffectTrial> trials = mapper.trials(repos);
        List<EffectMapper.CommitRow> commits = mapper.commits(repos);
        EffectMapper.Days days = mapper.days();
        List<Metric> m = List.of(time(trials), latency(commits), automatic(commits), complete(commits, now),
                kept(mapper.confirmedItems(repos)), recovery(mapper.outages()), cost(mapper.analysisCost()), used(days));
        LocalDate today = now.toLocalDate();
        return new Report(days.since, today, m, trials, line(days.since, today, m), markdown(days.since, today, m));
    }

    // ------------------------------------------------------------ 지표
    private static Metric time(List<EffectTrial> all) {
        List<EffectTrial> done = all.stream().filter(t -> "DONE".equals(t.step())).toList();
        long manual = done.stream().mapToLong(EffectTrial::manualSeconds).sum(), tool = done.stream().mapToLong(EffectTrial::toolSeconds).sum();
        int commits = done.stream().mapToInt(t -> t.commits).sum();
        boolean any = !done.isEmpty() && manual > 0;
        String value = !any ? "-" : tool == manual ? "차이 없음" : tool < manual ? pct(manual - tool, manual) + " 짧음" : pct(tool - manual, manual) + " 김";
        return new Metric("time", "정리 시간", value,
                any ? done.size() + "번 비교, 커밋 " + commits + "건: 손으로 " + span(manual) + " → " + span(tool) : "아직 재지 않음",
                "같은 저장소·기간의 커밋을 먼저 손으로, 그다음 logCraft 로 정리하며 스톱워치로 잼. 재지 않은 일의 절약 시간은 추정하지 않음",
                done.size() >= MIN_TRIALS && tool < manual,
                "같은 커밋 정리 시간 " + span(manual) + " → " + span(tool) + " (" + done.size() + "회 비교)",
                raw("trials", done.size(), "commits", commits, "manualSeconds", manual, "toolSeconds", tool));
    }

    private static Metric latency(List<EffectMapper.CommitRow> rows) {
        List<Long> s = rows.stream().filter(r -> r.firstAnalyzedAt != null)
                .map(r -> Math.max(0, Duration.between(r.gitCreatedAt, r.firstAnalyzedAt).toSeconds())).sorted().toList();
        boolean any = !s.isEmpty();
        long median = any ? percentile(s, 50) : 0, p90 = any ? percentile(s, 90) : 0;
        return new Metric("latency", "커밋에서 기록까지", any ? span(median) : "-",
                any ? "커밋 " + s.size() + "건의 가운데 값 (90%는 " + span(p90) + " 안)" : "저장소를 등록한 뒤의 커밋부터 셉니다",
                "커밋이 생긴 시각부터 첫 분석이 끝난 시각까지. PC 가 꺼져 있던 시간도 포함. 저장소를 등록하기 전의 옛 커밋은 뺌",
                s.size() >= MIN_COMMITS, "커밋 후 가운데 값 " + span(median) + " 만에 기록 (커밋 " + s.size() + "건)",
                raw("commits", s.size(), "medianSeconds", median, "p90Seconds", p90));
    }

    private static Metric automatic(List<EffectMapper.CommitRow> rows) {
        List<EffectMapper.CommitRow> done = rows.stream().filter(r -> r.firstAnalyzedAt != null && r.firstAuto != null).toList();
        long auto = done.stream().filter(r -> r.firstAuto).count();
        return ratio("automatic", "손대지 않고 처리", auto, done.size(), "커밋", MIN_COMMITS,
                "첫 분석이 버튼을 누르지 않고 끝난 커밋의 비율", "누르지 않고 자동 처리");
    }

    private static Metric complete(List<EffectMapper.CommitRow> rows, OffsetDateTime now) {
        long done = rows.stream().filter(r -> r.firstAnalyzedAt != null).count();
        long missed = rows.stream().filter(r -> r.firstAnalyzedAt == null && r.gitCreatedAt.isBefore(now.minus(GRACE))).count();
        return ratio("complete", "빠짐없이 기록", done, done + missed, "커밋", MIN_COMMITS,
                "저장소를 등록한 뒤의 분석 대상 커밋 가운데 분석이 끝난 비율. 하루가 지나도 끝나지 않으면 빠뜨린 것으로 셈", "빠짐없이 기록");
    }

    private static Metric kept(List<EffectMapper.ItemRow> rows) {
        List<EffectMapper.ItemRow> read = rows.stream().filter(r -> r.reviewedAt != null).toList();
        long same = read.stream().filter(r -> same(r.problem, r.aiProblem) && same(r.solution, r.aiSolution) && same(r.result, r.aiResult)).count();
        Metric m = ratio("kept", "AI 초안을 그대로 확정", same, read.size(), "작업", MIN_ITEMS,
                "확정한 작업 가운데 AI 가 쓴 문제·해결·결과를 한 글자도 고치지 않은 비율. 열어 보지 않고 확정한 작업은 뺌", "AI 초안을 고치지 않고 확정");
        int skipped = rows.size() - read.size();
        return skipped == 0 ? m : new Metric(m.key(), m.label(), m.value(), m.basis() + " (열어 보지 않고 확정한 " + skipped + "개는 뺌)", m.how(),
                m.enough(), m.phrase(), m.raw());
    }

    private static Metric recovery(EffectMapper.Outages o) {
        return new Metric("recovery", "연결 끊김 자동 복구", o.total == 0 ? "-" : o.automatic + " / " + o.total + "번",
                o.total == 0 ? "아직 끊긴 적이 없습니다" : "기다리던 커밋 " + o.waiting + "건을 잃지 않고 이어서 분석",
                "커밋을 분석하다 인터넷·AI 서비스 연결이 끊긴 뒤, 사람이 누르지 않고 다시 분석이 이어진 횟수. 지금 끊겨 있는 것은 세지 않음",
                o.automatic > 0, "연결 끊김 " + o.total + "번 중 " + o.automatic + "번 자동 복구",
                raw("outages", o.total, "automatic", o.automatic, "waitingCommits", o.waiting));
    }

    private static Metric cost(EffectMapper.Cost c) {
        double each = c.calls == 0 ? 0 : c.usd / c.calls;
        return new Metric("cost", "커밋 1건 분석 비용", c.calls == 0 ? "-" : String.format(Locale.ROOT, "$%.4f", each),
                c.calls == 0 ? "비용을 알려 주는 엔진을 쓰면 나옵니다" : "분석 " + c.calls + "번, 합계 " + String.format(Locale.ROOT, "$%.2f", c.usd) + " (모든 저장소)",
                "엔진이 API 정가로 계산해 알려 준 값의 평균. 구독으로 쓰면 실제로 청구된 돈이 아님",
                c.calls >= MIN_COMMITS, "커밋 1건 분석 추정 비용 " + String.format(Locale.ROOT, "$%.4f", each),
                raw("calls", c.calls, "usd", c.usd));
    }

    private static Metric used(EffectMapper.Days d) {
        return new Metric("used", "실제로 쓴 날", d.days + "일",
                d.days == 0 ? "켜 두면 1분마다 셉니다" : "켜져 있던 시간 " + span(d.minutes * 60) + ", 화면을 연 날 " + d.opened + "일",
                "프로그램이 켜져 있던 날. PC 가 잠든 시간은 빠짐. 화면은 연 횟수가 아니라 연 날만 셈",
                d.days >= MIN_DAYS, d.days + "일 사용",
                raw("days", d.days, "openedDays", d.opened, "minutes", d.minutes));
    }

    private static Metric ratio(String key, String label, long part, long total, String unit, int min, String how, String phrase) {
        String value = total == 0 ? "-" : pct(part, total);
        return new Metric(key, label, value, total == 0 ? "아직 없음" : unit + " " + total + " 가운데 " + part, how, total >= min,
                phrase + " " + value + " (" + part + "/" + total + ")", raw("count", part, "total", total));
    }

    // ------------------------------------------------------------ 요약
    private static String line(LocalDate since, LocalDate today, List<Metric> metrics) {
        String l = metrics.stream().filter(Metric::enough).map(Metric::phrase).collect(Collectors.joining(", "));
        return l.isEmpty() || since == null ? "" : since + " ~ " + today + ": " + l;
    }

    private static String markdown(LocalDate since, LocalDate today, List<Metric> metrics) {
        StringBuilder sb = new StringBuilder("측정 기간: ").append(since == null ? "-" : since + " ~ " + today).append("\n\n| 지표 | 값 | 근거 | 재는 방법 |\n| --- | --- | --- | --- |\n");
        for (Metric m : metrics) {
            sb.append("| ").append(m.label()).append(" | ").append(m.value()).append(" | ").append(m.basis()).append(m.enough() ? "" : " (표본이 아직 적음)")
                    .append(" | ").append(m.how()).append(" |\n");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ 시간 재기
    public long startTrial(Long repoId, LocalDate from, LocalDate to) {
        if (from == null || to == null) throw new IllegalArgumentException("정리할 기간을 고르세요");
        if (from.isAfter(to)) throw new IllegalArgumentException("기간 시작이 끝보다 늦습니다");
        if (mapper.runningTrials() > 0) throw new IllegalStateException("이미 재고 있는 것이 있습니다. 먼저 끝내거나 지우세요");
        int n = mapper.commitsIn(repoId, from, to);
        if (n < MIN_TRIAL_COMMITS) throw new IllegalArgumentException("이 기간의 커밋이 " + n + "건입니다. " + MIN_TRIAL_COMMITS + "건 이상인 기간을 고르세요");
        EffectTrial t = new EffectTrial();
        t.repositoryId = repoId;
        t.periodFrom = from;
        t.periodTo = to;
        t.commits = n;
        mapper.insertTrial(t);
        return t.id;
    }

    /** 다음 단계로: 손으로 끝 → logCraft 시작 → logCraft 끝. @return 알릴 말 */
    public String nextStep(long id) {
        EffectTrial t = NotFoundException.require(mapper.trial(id), "시간 재기");
        OffsetDateTime started = "MANUAL".equals(t.step()) ? t.manualStart : t.toolStart;
        if (t.running() && Duration.between(started, OffsetDateTime.now()).compareTo(MAX_TRIAL) > 0) {
            // 끝내는 것을 잊은 값은 쓰지 않는다
            if ("MANUAL".equals(t.step())) mapper.deleteTrial(id);
            else mapper.resetTool(id);
            return "네 시간이 넘어 잊은 것으로 보고 이번 값은 버렸습니다. 다시 재 주세요";
        }
        switch (t.step()) {
            case "MANUAL" -> {
                mapper.stamp(id, "manual_end");
                return "손으로 정리한 시간을 적었습니다. 이제 같은 기간을 logCraft 로 정리하며 재세요";
            }
            case "READY" -> {
                if (mapper.runningTrials() > 0) throw new IllegalStateException("이미 재고 있는 것이 있습니다. 먼저 끝내거나 지우세요");
                mapper.stamp(id, "tool_start");
                return "재기 시작했습니다. 같은 기간의 정리를 끝내면 '끝'을 누르세요";
            }
            case "TOOL" -> {
                mapper.stamp(id, "tool_end");
                return "비교 한 번을 마쳤습니다";
            }
            default -> throw new IllegalStateException("이미 끝난 비교입니다");
        }
    }

    public void deleteTrial(long id) {
        mapper.deleteTrial(id);
    }

    // ------------------------------------------------------------ 계산
    /** 줄바꿈·앞뒤 공백 차이는 화면에서 저장하면 생기므로 같은 글로 본다 */
    static boolean same(String a, String b) {
        return Objects.equals(norm(a), norm(b));
    }

    private static String norm(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    /** 가장 가까운 순위 방식 (nearest-rank): 실제로 있었던 값 하나를 고른다 */
    static long percentile(List<Long> sorted, int p) {
        return sorted.get(Math.max(0, (int) Math.ceil(p / 100.0 * sorted.size()) - 1));
    }

    /** 소수 첫째 자리까지 내림. 99.96% 를 100% 로 올려 말하지 않는다 */
    static String pct(long part, long total) {
        long tenths = part * 1000 / total;
        return tenths % 10 == 0 ? tenths / 10 + "%" : tenths / 10 + "." + tenths % 10 + "%";
    }

    static String span(long seconds) {
        if (seconds < 60) return seconds + "초";
        long m = seconds / 60;
        if (m < 60) return seconds % 60 == 0 || m >= 10 ? m + "분" : m + "분 " + seconds % 60 + "초";
        long h = m / 60;
        if (h < 48) return m % 60 == 0 ? h + "시간" : h + "시간 " + m % 60 + "분";
        return h / 24 + "일";
    }

    /** 화면에서 쓰는 같은 표기 */
    public static String format(long seconds) {
        return span(seconds);
    }

    private static Map<String, Object> raw(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** 내려받기: 계산에 쓴 숫자와 정의. 저장소 이름은 넣지 않는다 */
    public Map<String, Object> data(List<Long> repos) {
        Report r = report(repos);
        List<Map<String, Object>> metrics = new ArrayList<>();
        for (Metric m : r.metrics()) metrics.add(raw("key", m.key(), "label", m.label(), "value", m.value(), "enoughSamples", m.enough(), "definition", m.how(), "raw", m.raw()));
        return raw("since", String.valueOf(r.since()), "until", r.today().toString(), "allRepositories", repos == null || repos.isEmpty(), "metrics", metrics);
    }
}
