package dev.careerlog;

import dev.careerlog.domain.Repo;
import dev.careerlog.mapper.RepoMapper;
import dev.careerlog.mapper.SettingsMapper;
import dev.careerlog.service.Sanitizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExportPrivacyTest {

    @Test
    void sanitizerMasksClientNamesInAnyCaseAndBareDomains() {
        Repo r = new Repo();
        r.clientName = "Acme";
        r.projectName = "Acme 주문 시스템";
        r.exportName = "shop-api";
        RepoMapper repos = mock(RepoMapper.class);
        when(repos.findAll()).thenReturn(List.of(r));
        SettingsMapper settings = mock(SettingsMapper.class);
        when(settings.maskRules()).thenReturn(List.of());
        Sanitizer s = new Sanitizer(repos, settings);

        String out = s.sanitize("ACME 요청으로 acme 주문 화면 개선, api.acme.co.kr 와 dev@acme.com 연동, order_item 테이블");
        assertFalse(out.toLowerCase().contains("acme"), out);
        assertTrue(out.contains("(도메인)"), out);
        assertTrue(out.contains("(이메일)"), out);
        assertTrue(out.contains("(내부 식별자)"), out);
        assertTrue(s.sanitize("Spring Boot, MyBatis, 인덱스 추가").contains("Spring Boot"));
    }

    @Test
    void staleExportFilesAreDetectedOnlyIfThisProgramMadeThem(@TempDir Path root) throws Exception {
        Path projects = Files.createDirectories(root.resolve("projects"));
        String header = "<!-- career-log-assistant가 만든 파일입니다. 직접 고치면 다음 내보내기에서 덮어씁니다. -->\n\n# x\n";
        Files.writeString(projects.resolve("keep.md"), header);
        Files.writeString(projects.resolve("old.md"), header);
        Files.writeString(projects.resolve("mine.md"), "# 직접 쓴 파일\n");
        Files.writeString(root.resolve("README.md"), header);

        Method m = Class.forName("dev.careerlog.service.ExportService").getDeclaredMethod("staleFiles", Path.class, Set.class);
        m.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> stale = (List<String>) m.invoke(null, root, Set.of("projects/keep.md"));
        assertEquals(List.of("projects/old.md"), stale);
    }
}
