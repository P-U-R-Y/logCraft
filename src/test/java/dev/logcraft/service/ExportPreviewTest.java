package dev.logcraft.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 내보내기 미리보기의 비교 규칙: 같은 내용은 '그대로', 바뀐 줄만 보여 주기, 저장소 밖 경로 막기 */
class ExportPreviewTest {

    @Test
    void identicalTextHasNoChangedLines() {
        String t = "# shop-api\n\n## 주문 목록 성능 개선\n- 결과: p95 2.1초 → 0.6초\n";
        assertEquals(List.of(), ExportService.changedLines(t, t));
    }

    @Test
    void onlyTheAddedAndRemovedLinesAreListed() {
        String before = "# shop-api\n\n## A\n- 결과: 느림\n\n## B\n- 기술: Java\n";
        String after = "# shop-api\n\n## A\n- 결과: 빨라짐\n- 보강: CI 시간 → 3분\n\n## B\n- 기술: Java\n";
        assertEquals(List.of("- - 결과: 느림", "+ - 결과: 빨라짐", "+ - 보강: CI 시간 → 3분"),
                ExportService.changedLines(before, after));
    }

    @Test
    void lineEndingsDoNotCountAsChanges() {
        assertEquals(List.of(), ExportService.changedLines("a\r\nb\r\n", "a\nb\n"));
    }

    @Test
    void pathsOutsideTheExportRepositoryAreRefused() {
        Path root = Path.of("/tmp/career-log");
        // Windows 에서는 /tmp 가 현재 드라이브(D:\\tmp …)로 바뀌므로 절대 경로끼리 비교한다
        assertEquals(root.toAbsolutePath().normalize().resolve("projects/shop-api.md"), ExportService.safeResolve(root, "projects/shop-api.md"));
        assertThrows(IllegalStateException.class, () -> ExportService.safeResolve(root, "../outside.md"));
        assertThrows(IllegalStateException.class, () -> ExportService.safeResolve(root, "projects/../../x.md"));
    }
}
