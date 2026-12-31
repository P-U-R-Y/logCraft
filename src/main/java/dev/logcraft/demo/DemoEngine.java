package dev.logcraft.demo;

import dev.logcraft.llm.InputFrame;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import dev.logcraft.llm.LlmEngine;
import dev.logcraft.llm.LlmTask;
import dev.logcraft.llm.LlmUsageCapture;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 데모 모드 엔진. LLM 을 부르지 않고 시나리오에 미리 써 둔 결과를 돌려준다.
 * 수집 → 분석 → 묶기 → 요약 → 문서 → 비서까지 실제 코드 경로를 그대로 지나가게 하는 것이 목적이다.
 */
@Component
public class DemoEngine implements LlmEngine {

    private static final Pattern COMMIT_LINE = Pattern.compile("^\\[([0-9a-f]{40})] [^|]+\\|[^|]+\\| ([^|]+?) \\|", Pattern.MULTILINE);
    private static final Pattern WORK_BLOCK = Pattern.compile("^## \\[W(\\d+)] (.+)$", Pattern.MULTILINE);

    private final ObjectMapper om;
    private DemoScenario scenario;

    public DemoEngine(ObjectMapper om) {
        this.om = om;
    }

    private DemoScenario scenario() {
        if (scenario == null) scenario = DemoScenario.load(om);
        return scenario;
    }

    @Override
    public String name() {
        return "demo";
    }

    @Override
    public String modelLabel(LlmTask task) {
        return "demo";
    }

    @Override
    public String complete(LlmTask task, String system, String framed) {
        String user = InputFrame.unwrap(framed);
        String out = switch (task) {
            case COMMIT_ANALYSIS -> commitAnalysis(user);
            case WORK_GROUPING -> grouping(user);
            case WORK_SUMMARY -> summary(user);
            case DOCUMENT -> document(system, user);
            case ASSISTANT -> assistant(user);
            case SANITIZE -> user.replaceFirst("(?s)^.*?# 원문\\n", "");
            case SUGGEST -> system.contains("문서 종류") ? templateDraft(user) : maskSuggestions(user);
            case PING -> "OK";
        };
        // 사용량 화면이 비어 보이지 않게 글자 수로 대략 계산 (비용 없음)
        LlmUsageCapture.set(new LlmUsageCapture.Usage("demo", (system.length() + user.length()) / 3,
                Math.max(40, out.length() / 2), 0, 0, null, 40L));
        return out;
    }

    private String commitAnalysis(String user) {
        String subject = section(user, "## 커밋 메시지").lines().findFirst().orElse("").trim();
        return scenario().commitBySubject(subject)
                .map(c -> c.path("analysis").toString())
                .orElseGet(() -> fallbackAnalysis(subject));
    }

    private String fallbackAnalysis(String subject) {
        ObjectNode n = om.createObjectNode();
        n.put("summary", subject + " — 변경 내용을 기록했습니다.");
        n.put("type", "기능");
        n.putNull("problem");
        n.put("action", subject);
        n.putArray("tech");
        n.putNull("result");
        n.put("resume_value", "하");
        n.putArray("missing").add("변경 이유");
        n.put("draft", subject);
        return n.toString();
    }

    private String grouping(String user) {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        Matcher m = COMMIT_LINE.matcher(user);
        while (m.find()) {
            String hash = m.group(1), subject = m.group(2).trim();
            String title = scenario().commitBySubject(subject)
                    .map(c -> c.path("work").asString(null))
                    .flatMap(scope -> scope == null ? Optional.empty() : scenario().workByScope(scope))
                    .map(w -> w.path("title").asString(""))
                    .orElse(subject);
            groups.computeIfAbsent(title, k -> new ArrayList<>()).add(hash);
        }
        ObjectNode root = om.createObjectNode();
        ArrayNode arr = root.putArray("groups");
        groups.forEach((title, hashes) -> {
            ObjectNode g = arr.addObject().put("title", title);
            ArrayNode hs = g.putArray("hashes");
            hashes.forEach(hs::add);
        });
        return root.toString();
    }

    private String summary(String user) {
        String title = line(user, "작업 제목: ");
        return scenario().workByTitle(title).map(w -> w.path("summary").toString()).orElseGet(() -> {
            ObjectNode n = om.createObjectNode();
            n.putNull("problem");
            n.put("solution", title + " 작업을 했습니다.");
            n.putNull("result");
            n.putArray("tech_stack");
            n.put("impact", "하");
            n.put("resume_candidate", false);
            n.putArray("questions");
            return n.toString();
        });
    }

    /** 입력에 있는 작업 요약만으로 문서를 만든다 (근거 표시 포함) */
    private String document(String system, String user) {
        if (system.contains("(문서 번역)")) {
            return "> 데모 모드는 AI를 부르지 않아 원문을 그대로 보여 줍니다. 실제로는 " + line(system, "옮길 언어: ")
                    + " 로 옮깁니다.\n\n" + user.strip();
        }
        String kind = line(system, "문서 종류: ");
        String period = line(user, "대상 기간: ");
        List<Work> works = works(user);
        StringBuilder sb = new StringBuilder("# ").append(kind.replaceAll("\\s*\\(.*$", ""))
                .append(period.isBlank() ? "" : " (" + period + ")").append("\n\n");
        String lang = line(system, "작성 언어: ");
        if (!lang.isBlank() && !lang.startsWith("한국어")) {
            sb.append("> 데모 모드는 AI를 부르지 않아 미리 만든 한국어 예시를 보여 줍니다. 실제로는 ").append(lang).append(" 로 씁니다.\n\n");
        }
        if (system.contains("이번 달 한 일")) {
            sb.append("## 이번 달 한 일\n");
            for (Work w : works) sb.append("- ").append(w.title).append(": ").append(w.brief()).append(" (근거: W").append(w.id).append(")\n");
            sb.append("\n## 다음 달 계획\n- 기록에 근거가 없어 비워 둡니다. 계획을 메모로 남기면 함께 정리합니다.\n");
            return sb.toString();
        }
        if (kind.contains("회고")) { // 케이스 스터디: 배경 → 접근 → 결과
            for (Work w : works) {
                sb.append("## ").append(w.title).append("\n\n");
                if (w.problem != null) sb.append("**배경** ").append(w.problem).append("\n\n");
                if (w.solution != null) sb.append("**접근** ").append(w.solution).append("\n\n");
                sb.append("**결과** ").append(w.result != null ? w.result : "측정값이 아직 없습니다 — 보강 질문에 답하면 채워집니다.")
                        .append(" (근거: W").append(w.id).append(")\n\n");
            }
            return sb.toString();
        }
        if (system.contains("'## 핵심 성과'")) { // 기간 업무 보고
            List<Work> top = works.stream().filter(w -> w.highlight).limit(5).toList();
            sb.append("## 요약\n- 이 기간의 작업 ").append(works.size()).append("개를 정리했습니다.\n");
            for (Work w : top) sb.append("- ").append(w.title).append(" (근거: W").append(w.id).append(")\n");
            if (works.size() <= 5) {
                sb.append("\n## 한 일\n");
                for (Work w : works) sb.append(w.bullet());
                return sb.append("\n## 다음 계획\n- [다음 기간에 새로 할 일]\n").toString();
            }
            sb.append("\n## 핵심 성과\n");
            int n = 1;
            for (Work w : top) {
                sb.append("\n### ").append(n++).append(". ").append(w.title).append("\n\n");
                if (w.solution != null) sb.append("- **한 일:** ").append(w.solution).append(" (근거: W").append(w.id).append(")\n");
                if (w.result != null) sb.append("- **달라진 점:** ").append(w.result).append(" (근거: W").append(w.id).append(")\n");
            }
            sb.append("\n## 다음 계획\n- [다음 기간에 새로 할 일]\n\n## 별첨. 상세 내역\n");
            for (Work w : works) if (!top.contains(w)) sb.append(w.bullet());
            return sb.toString();
        }
        List<Work> main = works.stream().filter(w -> w.highlight).toList();
        List<Work> rest = works.stream().filter(w -> !w.highlight).toList();
        sb.append("## 주요 작업\n");
        for (Work w : main.isEmpty() ? works : main) sb.append(w.bullet());
        if (!main.isEmpty() && !rest.isEmpty()) {
            sb.append("\n## 그 밖의 작업\n");
            for (Work w : rest) sb.append(w.bullet());
        }
        sb.append("\n## 요약\n- 작업 ").append(works.size()).append("개, 그중 주요 작업 ").append(main.size()).append("개.\n");
        return sb.toString();
    }

    private String assistant(String user) {
        List<Work> works = works(user);
        if (works.isEmpty()) return "아직 정리할 작업 기록이 없습니다. 작업 화면에서 '모든 저장소 묶기'를 먼저 해 주세요.";
        StringBuilder sb = new StringBuilder("기록을 기준으로 정리했습니다.\n\n");
        Map<String, List<Work>> byProject = new LinkedHashMap<>();
        for (Work w : works) byProject.computeIfAbsent(w.project, k -> new ArrayList<>()).add(w);
        byProject.forEach((p, ws) -> {
            sb.append("### ").append(p).append('\n');
            for (Work w : ws) sb.append("- **").append(w.title).append("** — ").append(w.brief()).append(" (W").append(w.id).append(")\n");
            sb.append('\n');
        });
        sb.append("결과 수치가 비어 있는 작업은 '질문' 화면에서 보강하면 더 구체적으로 정리할 수 있어요.");
        return sb.toString();
    }

    /** 설명에 나온 주기·독자로 그럴듯한 초안 */
    private String templateDraft(String user) {
        String d = user.replaceFirst("(?s)^# 설명\\s*", "").trim();
        boolean weekly = d.contains("주간") || d.contains("매주");
        boolean external = d.contains("외부") || d.contains("고객") || d.contains("이력서") || d.contains("발표");
        ObjectNode n = om.createObjectNode();
        n.put("name", weekly ? "주간 공유" : (d.length() > 18 ? d.substring(0, 18) : d));
        n.put("instruction", (weekly ? "'## 이번 주 한 일', '## 다음 주 계획' 두 칸으로 쓴다.\n" : "'## 요약', '## 주요 작업' 순서로 쓴다.\n")
                + "작업 하나를 한 줄로, 결과 수치가 있으면 앞에 둔다.\n"
                + (d.contains("짧") || d.contains("슬랙") ? "채팅에 붙여 넣을 수 있게 10줄 안으로 짧게." : "읽는 사람이 바로 이해하게 평이한 말투로."));
        n.put("external", external);
        return n.toString();
    }

    /** 시나리오의 가상 저장소에서 지울 만한 이름 */
    private String maskSuggestions(String user) {
        ObjectNode root = om.createObjectNode();
        ArrayNode terms = root.putArray("terms");
        if (user.contains("shop-api")) terms.addObject().put("term", "shop-api").put("replacement", "주문 서비스").put("reason", "내부 저장소 이름");
        if (user.contains("결제 대행사")) terms.addObject().put("term", "결제 대행사").put("replacement", "외부 결제사").put("reason", "협력사를 짐작할 수 있는 표현");
        return root.toString();
    }

    // ------------------------------------------------------------------ 입력 읽기
    private record Work(long id, String title, String project, String problem, String solution, String result, boolean highlight) {
        String brief() {
            if (result != null) return result;
            if (solution == null) return "작업을 했습니다.";
            int dot = solution.indexOf(". ");
            return dot > 0 ? solution.substring(0, dot + 1) : solution;
        }

        String bullet() {
            return "- **" + title + "** — " + brief() + " (근거: W" + id + ")\n";
        }
    }

    private static List<Work> works(String user) {
        List<Work> out = new ArrayList<>();
        Matcher m = WORK_BLOCK.matcher(user);
        List<int[]> spans = new ArrayList<>();
        List<String[]> heads = new ArrayList<>();
        while (m.find()) {
            spans.add(new int[]{m.start(), m.end()});
            heads.add(new String[]{m.group(1), m.group(2).trim()});
        }
        for (int i = 0; i < spans.size(); i++) {
            String block = user.substring(spans.get(i)[1], i + 1 < spans.size() ? spans.get(i + 1)[0] : user.length());
            String project = line(block, "- 프로젝트: ").replaceAll(" /.*$", "");
            out.add(new Work(Long.parseLong(heads.get(i)[0]), heads.get(i)[1], project.isBlank() ? "프로젝트" : project,
                    blankToNull(line(block, "- 문제: ")), blankToNull(line(block, "- 해결: ")), blankToNull(line(block, "- 결과: ")),
                    block.contains("주요 성과: 예")));
        }
        return out;
    }

    private static String section(String text, String header) {
        int i = text.indexOf(header);
        return i < 0 ? "" : text.substring(i + header.length()).stripLeading();
    }

    private static String line(String text, String prefix) {
        for (String l : text.split("\\R")) if (l.startsWith(prefix)) return l.substring(prefix.length()).trim();
        return "";
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
