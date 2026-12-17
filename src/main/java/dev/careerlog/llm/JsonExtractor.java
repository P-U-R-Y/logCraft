package dev.careerlog.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** 모델 답에서 JSON 부분만 꺼낸다 (```json 펜스나 앞뒤 설명이 붙어도 동작). */
public final class JsonExtractor {

    private JsonExtractor() {}

    public static JsonNode extract(ObjectMapper om, String text) {
        if (text == null) throw new LlmException("빈 응답");
        String t = text.trim();
        int fence = t.indexOf("```");
        if (fence >= 0) {
            int start = t.indexOf('\n', fence);
            int end = t.indexOf("```", start + 1);
            if (start > 0 && end > start) t = t.substring(start + 1, end).trim();
        }
        int obj = t.indexOf('{');
        int arr = t.indexOf('[');
        int begin = obj < 0 ? arr : (arr < 0 ? obj : Math.min(obj, arr));
        if (begin < 0) throw new LlmException("JSON을 찾지 못했습니다: " + abbreviate(text));
        char open = t.charAt(begin);
        char close = open == '{' ? '}' : ']';
        int last = t.lastIndexOf(close);
        if (last <= begin) throw new LlmException("JSON이 닫히지 않았습니다: " + abbreviate(text));
        try {
            return om.readTree(t.substring(begin, last + 1));
        } catch (Exception e) {
            throw new LlmException("JSON 파싱 실패: " + e.getMessage() + " / " + abbreviate(text), e);
        }
    }

    public static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || v.isNull()) return null;
        String s = v.isTextual() ? v.asText() : v.toString();
        s = s.trim();
        return s.isEmpty() || s.equalsIgnoreCase("null") ? null : s;
    }

    private static String abbreviate(String s) {
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }
}
