package dev.logcraft.web;

import dev.logcraft.llm.LlmRouter;
import dev.logcraft.service.EffectService;
import dev.logcraft.domain.Status;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** 템플릿에서 쓰는 작은 도우미: ${@views.list(json)} */
@Component("views")
public class Views {

    private final ObjectMapper om;

    public Views(ObjectMapper om) {
        this.om = om;
    }

    /** JSON 문자열 배열 → List<String> */
    public List<String> list(String json) {
        List<String> out = new ArrayList<>();
        if (json == null || json.isBlank()) return out;
        try {
            for (JsonNode n : om.readTree(json)) out.add(n.isString() ? n.asString("") : n.toString());
        } catch (Exception ignore) {
        }
        return out;
    }

    /** files JSON → 파일 목록 */
    public List<JsonNode> files(String json) {
        List<JsonNode> out = new ArrayList<>();
        if (json == null) return out;
        try {
            om.readTree(json).forEach(out::add);
        } catch (Exception ignore) {
        }
        return out;
    }

    /** DB 시각(UTC)을 이 PC의 시간대로 표시 */
    public String fmt(OffsetDateTime t, String pattern) {
        if (t == null) return "";
        return t.atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern));
    }

    /** 12,345 → 12.3k, 1,234,567 → 1.23M */
    public String num(long n) {
        if (n < 1000) return String.valueOf(n);
        if (n < 1_000_000) return String.format("%.1fk", n / 1000.0);
        return String.format("%.2fM", n / 1_000_000.0);
    }

    /** 95초 → 1분 35초 */
    public String span(long seconds) {
        return EffectService.format(seconds);
    }

    public String usd(double v) {
        return v == 0 ? "$0" : (v < 0.01 ? String.format("$%.4f", v) : String.format("$%.2f", v));
    }

    public String secs(long ms) {
        return ms < 1000 ? ms + "ms" : String.format("%.1f초", ms / 1000.0);
    }

    /** 0~100 사이 비율 (막대 높이용) */
    public double pct(double value, double max) {
        if (max <= 0) return 0;
        return Math.max(0, Math.min(100, value * 100.0 / max));
    }

    public String csv(String json) {
        return String.join(", ", list(json));
    }

    /** 기록에 남은 모델 이름: 모델을 정하지 않으면 엔진 코드가 남는다. claude-cli:sonnet → Claude Code · sonnet */
    public String model(String m) {
        if (m == null) return "";
        int i = m.indexOf(':');
        String engine = LlmRouter.LABELS.get(i < 0 ? m : m.substring(0, i));
        return engine == null ? m : engine + (i < 0 ? "" : " · " + m.substring(i + 1));
    }

    /** 내보내기 결과 */
    public String exportLabel(String s) {
        return switch (s == null ? "" : s) {
            case Status.Export.PUSHED -> "올림";
            case Status.Export.COMMITTED -> "커밋만 함";
            case Status.Export.NO_CHANGE -> "바뀐 것 없음";
            case Status.Export.FAILED -> "실패";
            default -> s;
        };
    }

    public String statusLabel(String s) {
        if (s == null) return "";
        return switch (s) {
            case Status.Commit.PENDING -> "분석 대기";
            case Status.Commit.DONE -> "분석 완료";
            case Status.Commit.SKIPPED -> "분석 제외";
            case Status.Commit.FAILED -> "분석 실패";
            case "SUPERSEDED" -> "사라진 커밋";
            case Status.Work.DRAFT -> "초안";
            case Status.Work.CONFIRMED -> "확정";
            default -> s;
        };
    }
}
