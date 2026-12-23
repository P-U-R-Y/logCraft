package dev.logcraft.web;

import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import java.util.ArrayList;
import java.util.List;

/** 목록 한 페이지. page는 1부터 센다. */
public record Page<T>(List<T> items, int page, int size, long total, String baseUrl) {

    public Page(List<T> items, int page, int size, long total) {
        this(items, page, size, total, currentBase());
    }

    public interface Loader<T> {
        List<T> load(int limit, int offset);
    }

    /** 한 쪽을 읽는다. 지우거나 걸러서 그 쪽이 없어졌으면 빈 화면 대신 마지막 쪽을 보여 준다 */
    public static <T> Page<T> load(Integer page, int size, long total, Loader<T> loader) {
        int last = (int) Math.max(1, (total + size - 1) / size), n = Math.min(clamp(page), last);
        return new Page<>(loader.load(size, offset(n, size)), n, size, total);
    }

    /** 지금 요청 주소에서 page 파라미터를 뺀 것 (검색 조건 유지용) */
    private static String currentBase() {
        try {
            var u = ServletUriComponentsBuilder.fromCurrentRequest()
                    .replaceQueryParam("page").build();
            String q = u.getQuery();
            return u.getPath() + "?" + (q == null || q.isEmpty() ? "" : q + "&");
        } catch (Exception e) {
            return "?";
        }
    }

    /** n 페이지 주소 (템플릿의 th:href 에서 쓴다. 템플릿에서는 빈(@views) 호출이 막혀 있어 여기서 만든다) */
    public String url(int n, String anchor) {
        return baseUrl + "page=" + n + (anchor == null || anchor.isBlank() ? "" : "#" + anchor);
    }

    public static int clamp(Integer page) {
        return page == null || page < 1 ? 1 : page;
    }

    public static int offset(int page, int size) {
        return (page - 1) * size;
    }

    public int totalPages() {
        return (int) Math.max(1, (total + size - 1) / size);
    }

    public boolean hasPrev() {
        return page > 1;
    }

    public boolean hasNext() {
        return page < totalPages();
    }

    /** 화면에 보이는 첫 번째·마지막 항목 번호 (1부터) */
    public long from() {
        return total == 0 ? 0 : (long) (page - 1) * size + 1;
    }

    public long to() {
        return Math.min(total, (long) page * size);
    }

    /** 페이지 번호 목록. 멀리 떨어진 구간은 0(…)으로 접는다. 예: 1 0 4 5 [6] 7 8 0 20 */
    public List<Integer> numbers() {
        int last = totalPages();
        List<Integer> out = new ArrayList<>();
        for (int i = 1; i <= last; i++) {
            if (i == 1 || i == last || Math.abs(i - page) <= 2) {
                out.add(i);
            } else if (!out.isEmpty() && out.get(out.size() - 1) != 0) {
                out.add(0);
            }
        }
        return out;
    }
}
