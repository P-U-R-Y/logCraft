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
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 효과: 이 프로그램이 실제로 해낸 것을 숫자로. 세 가지를 지킨다.
 * <ol>
 *   <li>기록한 사실만 센다. 재지 않은 것(전체 절약 시간 등)은 추정해서 만들지 않는다</li>
 *   <li>값마다 분모와 표본 수를 함께 보여 준다. 표본이 적으면 '아직 적음'이라고 하고 요약 문장에 넣지 않는다</li>
 *   <li>값이 좋아 보이게 만드는 경우를 없앤다: 등록 전의 옛 커밋과 열어 보지 않은 확정은 빼고, 지운 초안은 넣고, 시간 비교는 순서를 번갈아 잰다</li>
 * </ol>
 * 핵심은 네 가지다: 시간이 줄었나 → 쓸 기록이 되나 → AI 글이 쓸 만한가 → 손이 가지 않나. 나머지(쓴 날·끊김)는 맥락으로만 보여 준다.
 */
@Service
public class EffectService {

    static final int MIN_COMMITS = 30, MIN_ITEMS = 10, MIN_TRIALS_EACH = 2, MIN_DAYS = 7, MIN_OUTAGES = 3;
    /** 한 번에 재는 최소 커밋 수, 자리를 비운 것으로 보는 시간 */
    static final int MIN_TRIAL_COMMITS = 5;
    static final Duration MAX_TRIAL = Duration.ofHours(4);
    /** 아직 분석하지 않았어도 이 시간 안에는 '빠뜨린 것'이 아니라 진행 중으로 본다 */
    static final Duration GRACE = Duration.ofDays(1);

    /** 확정할 시간을 준 뒤에 '기록이 됐는지'를 본다 */
    static final Duration SETTLE = Duration.ofDays(7);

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
     * @param core 핵심 지표인지 (아니면 맥락으로 작게)
     * @param raw 계산에 쓴 숫자 그대로 (내려받기용)
     */
    public record Metric(String key, String label, String value, String basis, String how, boolean enough, String phrase, boolean core, Map<String, Object> raw) {}

    /** 프롬프트 버전별 AI 초안 성적: 프롬프트를 고친 것이 나아졌는지 */
    public record PromptScore(String version, int decided, int kept, String value) {}

    public record Report(LocalDate since, LocalDate today, List<Metric> metrics, List<EffectTrial> trials, List<PromptScore> prompts, String line, String markdown) {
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
        List<EffectMapper.ItemRow> items = mapper.confirmedItems(repos);
        List<String> removed = mapper.removedDrafts(repos);
        List<Metric> m = List.of(time(trials), adopted(commits, now), kept(items, removed), handsFree(commits, now), used(days), recovery(mapper.outages()));
        LocalDate today = now.toLocalDate();
        return new Report(days.since, today, m, trials, prompts(items, removed), line(days.since, today, m), markdown(days.since, today, m));
    }

    // ------------------------------------------------------------ 지표
    private static Metric time(List<EffectTrial> all) {
        List<EffectTrial> done = all.stream().filter(EffectTrial::done).toList();
        long manual = done.stream().mapToLong(EffectTrial::manualSeconds).sum(), tool = done.stream().mapToLong(EffectTrial::toolSeconds).sum();
        int commits = done.stream().mapToInt(t -> t.commits).sum();
        long toolFirst = done.stream().filter(t -> t.toolFirst).count(), manualFirst = done.size() - toolFirst;
        boolean any = !done.isEmpty() && manual > 0;
        String value = !any ? "-" : tool == manual ? "차이 없음" : tool < manual ? pct(manual - tool, manual) + " 짧음" : pct(tool - manual, manual) + " 김";
        return new Metric("time", "정리 시간", value,
                any ? "커밋 " + commits + "건: 손으로 " + span(manual) + " → " + span(tool) + " (손으로 먼저 " + manualFirst + "번, logCraft 먼저 " + toolFirst + "번)" : "아직 재지 않음",
                "같은 저장소·기간의 커밋을 두 방법으로 정리하며 스톱워치로 잼. 나중에 한 쪽이 유리하므로 순서를 번갈아 재고, 이미 확정했거나 잰 기간은 받지 않음. 재지 않은 절약 시간은 추정하지 않음",
                manualFirst >= MIN_TRIALS_EACH && toolFirst >= MIN_TRIALS_EACH && tool < manual,
                "같은 커밋 " + commits + "건 정리 시간 " + span(manual) + " → " + span(tool) + " (순서를 바꿔 가며 " + done.size() + "회 비교)", true,
                raw("trials", done.size(), "manualFirst", manualFirst, "toolFirst", toolFirst, "commits", commits, "manualSeconds", manual, "toolSeconds", tool));
    }

    /** 분석만 하고 쌓아 두면 쓸모가 없다: 커밋이 사람이 확정한 기록까지 갔는지 */
    private static Metric adopted(List<EffectMapper.CommitRow> rows, OffsetDateTime now) {
        List<EffectMapper.CommitRow> old = rows.stream().filter(r -> r.firstAnalyzedAt != null && !r.replaced && r.gitCreatedAt.isBefore(now.minus(SETTLE))).toList();
        List<EffectMapper.CommitRow> due = old.stream().filter(r -> !"대상 아님".equals(r.resumeValue)).toList();
        long used = due.stream().filter(r -> r.confirmed).count(), drafted = due.stream().filter(r -> r.drafted).count();
        long loose = due.size() - used - drafted, excluded = old.size() - due.size();
        List<String> notes = new ArrayList<>();
        if (drafted > 0) notes.add("확인을 기다리는 초안에 " + drafted);
        if (loose > 0) notes.add("작업에 묶이지 않음 " + loose);
        if (excluded > 0) notes.add("기록할 것이 없어 뺀 커밋 " + excluded);
        return noted(ratio("adopted", "확정한 기록이 된 커밋", used, due.size(), "7일 지난 커밋", MIN_COMMITS,
                "분석한 커밋 가운데 사람이 확정한 작업에 든 비율. 오타 수정처럼 기록할 것이 없다고 분석된 커밋은 뺌. 확정할 시간을 주려고 7일 지난 커밋만 셈",
                "커밋을 확정 기록으로 남긴 비율", raw("inDraft", drafted, "ungrouped", loose, "excluded", excluded)), notes);
    }

    private static boolean kept(EffectMapper.ItemRow r) {
        return same(r.problem, r.aiProblem) && same(r.solution, r.aiSolution) && same(r.result, r.aiResult);
    }

    private static Metric kept(List<EffectMapper.ItemRow> rows, List<String> removed) {
        List<EffectMapper.ItemRow> read = rows.stream().filter(r -> r.reviewedAt != null).toList();
        long same = read.stream().filter(EffectService::kept).count();
        long p = read.stream().filter(r -> !same(r.problem, r.aiProblem)).count(), s = read.stream().filter(r -> !same(r.solution, r.aiSolution)).count(),
                e = read.stream().filter(r -> !same(r.result, r.aiResult)).count();
        List<String> notes = new ArrayList<>();
        if (p + s + e > 0) notes.add("고친 곳: 문제 " + p + ", 해결 " + s + ", 결과 " + e);
        if (!removed.isEmpty()) notes.add("지운 초안 " + removed.size());
        int skipped = rows.size() - read.size();
        if (skipped > 0) notes.add("열어 보지 않고 확정한 " + skipped + "개는 뺌");
        return noted(ratio("kept", "AI 글을 그대로 쓴 비율", same, read.size() + removed.size(), "판단한 초안", MIN_ITEMS,
                "열어 보고 확정했거나 지운 초안 가운데 문제·해결·결과를 한 글자도 고치지 않고 확정한 비율. 지운 초안은 쓰지 못한 것으로 셈. 제목·기술 태그는 비교하지 않고, 다시 만든 초안은 마지막 것만 봄",
                "AI 글을 고치지 않고 확정", raw("editedProblem", p, "editedSolution", s, "editedResult", e, "removed", removed.size(), "unreadConfirmed", skipped)), notes);
    }

    private static List<PromptScore> prompts(List<EffectMapper.ItemRow> rows, List<String> removed) {
        Map<String, int[]> by = new TreeMap<>();
        for (EffectMapper.ItemRow r : rows) {
            if (r.reviewedAt == null) continue;
            int[] c = by.computeIfAbsent(r.promptVersion == null ? "-" : r.promptVersion, k -> new int[2]);
            c[0]++;
            if (kept(r)) c[1]++;
        }
        for (String v : removed) by.computeIfAbsent(v, k -> new int[2])[0]++;
        return by.entrySet().stream().map(x -> new PromptScore(x.getKey(), x.getValue()[0], x.getValue()[1], pct(x.getValue()[1], x.getValue()[0]))).toList();
    }

    /** 자동으로 처리했는지와 빠뜨리지 않았는지를 하나로: 사람이 눌러 분석한 것도, 끝내 못 한 것도 '손이 간 것'이다 */
    private static Metric handsFree(List<EffectMapper.CommitRow> rows, OffsetDateTime now) {
        List<EffectMapper.CommitRow> done = rows.stream().filter(r -> r.firstAnalyzedAt != null).toList();
        long auto = done.stream().filter(r -> Boolean.TRUE.equals(r.firstAuto)).count();
        long missed = rows.stream().filter(r -> r.firstAnalyzedAt == null && r.gitCreatedAt.isBefore(now.minus(GRACE))).count();
        List<Long> s = done.stream().map(r -> Math.max(0, Duration.between(r.gitCreatedAt, r.firstAnalyzedAt).toSeconds())).sorted().toList();
        long median = s.isEmpty() ? 0 : percentile(s, 50), p90 = s.isEmpty() ? 0 : percentile(s, 90);
        return noted(ratio("handsFree", "알아서 분석한 커밋", auto, done.size() + missed, "커밋", MIN_COMMITS,
                "저장소를 등록한 뒤의 커밋이 버튼을 누르지 않고 분석까지 끝난 비율. 직접 눌렀거나 하루 넘게 끝나지 않은 것은 실패로 셈. 걸린 시간에는 PC 가 꺼져 있던 시간도 포함",
                "누르지 않고 분석까지 완료", raw("manual", done.size() - auto, "missed", missed, "medianSeconds", median, "p90Seconds", p90)),
                s.isEmpty() ? List.of() : List.of("가운데 값 " + span(median), "90%는 " + span(p90) + " 안에"));
    }

    private static Metric recovery(EffectMapper.Outages o) {
        return new Metric("recovery", "연결 끊김 자동 복구", o.total == 0 ? "-" : o.automatic + " / " + o.total + "번",
                o.total == 0 ? "아직 끊긴 적이 없습니다" : "기다리던 커밋 " + o.waiting + "건을 이어서 분석",
                "커밋을 분석하다 인터넷·AI 서비스 연결이 끊긴 뒤, 사람이 누르지 않고 다시 분석이 이어진 횟수. 지금 끊겨 있는 것은 세지 않음",
                o.total >= MIN_OUTAGES && o.automatic > 0, "연결 끊김 " + o.total + "번 중 " + o.automatic + "번 자동 복구", false,
                raw("outages", o.total, "automatic", o.automatic, "waitingCommits", o.waiting));
    }

    private static Metric used(EffectMapper.Days d) {
        return new Metric("used", "화면을 연 날", d.opened + "일", "프로그램이 켜져 있던 " + d.days + "일 가운데",
                "자동 시작으로 켜지기만 한 날은 쓴 날로 치지 않음. 연 횟수가 아니라 날짜로 셈",
                d.days >= MIN_DAYS && d.opened > 0, d.days + "일 운영 (직접 쓴 날 " + d.opened + "일)", false,
                raw("runningDays", d.days, "openedDays", d.opened, "runningMinutes", d.minutes));
    }

    private static Metric noted(Metric m, List<String> notes) {
        return notes.isEmpty() || "-".equals(m.value()) ? m : new Metric(m.key(), m.label(), m.value(), m.basis() + " (" + String.join(", ", notes) + ")", m.how(),
                m.enough(), m.phrase(), m.core(), m.raw());
    }

    private static Metric ratio(String key, String label, long part, long total, String unit, int min, String how, String phrase, Map<String, Object> more) {
        String value = total == 0 ? "-" : pct(part, total);
        Map<String, Object> raw = raw("count", part, "total", total);
        raw.putAll(more);
        return new Metric(key, label, value, total == 0 ? "아직 없음" : unit + " " + total + " 가운데 " + part, how, total >= min,
                phrase + " " + value + " (" + part + "/" + total + ")", true, raw);
    }

    // ------------------------------------------------------------ 요약
    private static String line(LocalDate since, LocalDate today, List<Metric> metrics) {
        String l = metrics.stream().filter(Metric::enough).map(Metric::phrase).collect(Collectors.joining(", "));
        return l.isEmpty() || since == null ? "" : since + " ~ " + today + ": " + l;
    }

    private static String markdown(LocalDate since, LocalDate today, List<Metric> metrics) {
        StringBuilder sb = new StringBuilder("측정 기간: ").append(since == null ? "-" : since + " ~ " + today).append("\n\n| 지표 | 값 | 근거 | 재는 방법 |\n| --- | --- | --- | --- |\n");
        for (Metric m : metrics) {
            if (!m.core() && !m.enough()) continue;   // 맥락 값은 말할 만큼 모였을 때만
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
        int ready = mapper.confirmedIn(repoId, from, to);
        if (ready > 0) throw new IllegalArgumentException("이 기간에는 이미 확정한 작업의 커밋이 " + ready + "건 있어 logCraft 쪽이 유리합니다. 아직 확정하지 않은 기간을 고르세요");
        List<EffectTrial> before = mapper.trials(List.of());
        // 한 번 잰 커밋은 이미 아는 내용이고, 다시 재면 커밋 수가 두 번 세어진다
        before.stream().filter(x -> (repoId == null || x.repositoryId == null || repoId.equals(x.repositoryId)) && !x.periodFrom.isAfter(to) && !x.periodTo.isBefore(from))
                .findFirst().ifPresent(x -> {
                    throw new IllegalArgumentException("이미 잰 기간(" + x.periodFrom + " ~ " + x.periodTo + ")과 겹칩니다. 다른 기간이나 저장소를 고르세요");
                });
        EffectTrial t = new EffectTrial();
        t.toolFirst = before.stream().filter(x -> x.toolFirst).count() * 2 < before.size();   // 적게 한 순서부터
        t.repositoryId = repoId;
        t.periodFrom = from;
        t.periodTo = to;
        t.commits = n;
        mapper.insertTrial(t);
        return t.id;
    }

    public boolean toolFirst(long id) {
        return mapper.trial(id).toolFirst;
    }

    /** 다음 단계로: 첫 번째 끝 → 두 번째 시작 → 두 번째 끝. @return 알릴 말 */
    public String nextStep(long id) {
        EffectTrial t = NotFoundException.require(mapper.trial(id), "시간 재기");
        String side = t.toolTurn() ? "tool" : "manual", name = t.toolTurn() ? "logCraft 로" : "손으로";
        if (t.running() && Duration.between(t.toolTurn() ? t.toolStart : t.manualStart, OffsetDateTime.now()).compareTo(MAX_TRIAL) > 0) {
            // 끝내는 것을 잊은 값은 쓰지 않는다
            if ("FIRST".equals(t.step())) mapper.deleteTrial(id);
            else mapper.clear(id, side + "_start");
            return "네 시간이 넘어 잊은 것으로 보고 이번 값은 버렸습니다. 다시 재 주세요";
        }
        switch (t.step()) {
            case "FIRST" -> {
                mapper.stamp(id, side + "_end");
                return name + " 정리한 시간을 적었습니다. 이제 같은 기간을 " + (t.toolFirst ? "손으로" : "logCraft 로") + " 정리하며 재세요";
            }
            case "READY" -> {
                if (mapper.runningTrials() > 0) throw new IllegalStateException("이미 재고 있는 것이 있습니다. 먼저 끝내거나 지우세요");
                mapper.stamp(id, side + "_start");
                return name + " 재기 시작했습니다. 첫 번째와 같은 수준까지 정리한 뒤 '끝'을 누르세요";
            }
            case "SECOND" -> {
                mapper.stamp(id, side + "_end");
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
        return raw("since", String.valueOf(r.since()), "until", r.today().toString(), "allRepositories", repos == null || repos.isEmpty(), "metrics", metrics,
                "draftsByPrompt", r.prompts());
    }
}
