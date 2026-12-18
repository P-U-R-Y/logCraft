package dev.logcraft.service;

import org.mockito.ArgumentMatcher;
import org.mockito.ArgumentMatchers;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.support.NotFoundException;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.Repo;
import dev.logcraft.mapper.RepoMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 저장소 등록·수정의 입력 검증: DB 오류 대신 무엇을 고치면 되는지 알려 주는지 */
class RepoValidationTest {

    RepoMapper mapper;
    RuntimeConfig cfg;
    RepoService service;
    List<Repo> stored;

    @BeforeEach
    void setUp() {
        mapper = mock(RepoMapper.class);
        cfg = mock(RuntimeConfig.class);
        stored = new ArrayList<>();
        when(mapper.findAll()).thenAnswer(i -> stored);
        doAnswer(i -> {
            Repo r = i.getArgument(0);
            r.id = (long) stored.size() + 1;
            stored.add(r);
            return null;
        }).when(mapper).insert(any());
        service = new RepoService(mapper, null, null, cfg, mock(CommitMapper.class));
    }

    private static Path gitRepo(Path base, String name) throws Exception {
        Path dir = Files.createDirectories(base.resolve(name));
        assertEquals(0, new ProcessBuilder("git", "init", "-q", dir.toString()).start().waitFor());
        return dir;
    }

    private static Repo at(Path p) {
        Repo r = new Repo();
        r.localPath = p.toString();
        return r;
    }

    @Test
    void missingFolderAndNonGitFolderGetPlainMessages(@TempDir Path tmp) throws Exception {
        var e1 = assertThrows(IllegalArgumentException.class, () -> service.register(at(tmp.resolve("nope"))));
        assertTrue(e1.getMessage().startsWith("폴더가 없습니다"), e1.getMessage());
        Path plain = Files.createDirectories(tmp.resolve("plain"));
        var e2 = assertThrows(IllegalArgumentException.class, () -> service.register(at(plain)));
        assertTrue(e2.getMessage().startsWith("git 저장소가 아닙니다"), e2.getMessage());
        verify(mapper, never()).insert(any());
    }

    @Test
    void sameRepositoryCannotBeRegisteredTwiceEvenFromASubfolder(@TempDir Path tmp) throws Exception {
        Path repo = gitRepo(tmp, "shop-api");
        service.register(at(repo));
        Path sub = Files.createDirectories(repo.resolve("src"));
        var e = assertThrows(IllegalArgumentException.class, () -> service.register(at(sub)));
        assertTrue(e.getMessage().startsWith("이미 등록한 저장소입니다: shop-api"), e.getMessage());
        assertTrue(e.getMessage().contains("하위 폴더"));
        assertEquals(1, stored.size());
    }

    @Test
    void defaultsAndTrimmingOnRegister(@TempDir Path tmp) throws Exception {
        Repo r = at(gitRepo(tmp, "Shop API"));
        r.name = "   ";
        r.projectName = "  주문 시스템  ";
        r.exportName = "!!!";
        service.register(r);
        assertEquals("Shop API", r.name, "비우면 폴더 이름");
        assertEquals("주문 시스템", r.projectName);
        assertEquals("shop-api", r.exportName, "정리하고 남는 게 없으면 다음 후보(폴더 이름)");
    }

    @Test
    void lengthAndPeriodRules() {
        Repo r = new Repo();
        r.name = "a".repeat(201);
        var e = assertThrows(IllegalArgumentException.class, () -> service.normalize(r, "x"));
        assertTrue(e.getMessage().contains("표시 이름") && e.getMessage().contains("200자"), e.getMessage());

        Repo p = new Repo();
        p.periodStart = LocalDate.of(2026, 5, 1);
        p.periodEnd = LocalDate.of(2026, 4, 1);
        assertThrows(IllegalArgumentException.class, () -> service.normalize(p, "x"));

        Repo b = new Repo();
        b.backfillFrom = LocalDate.now().plusDays(3);
        assertThrows(IllegalArgumentException.class, () -> service.normalize(b, "x"));
    }

    @Test
    void exportNameIsAlwaysASafeFileName() {
        assertEquals("shop-api", RepoService.exportName("Shop API"));
        assertEquals("..-etc-passwd", RepoService.exportName("../etc/passwd"), "경로 구분자는 남지 않는다");
        assertEquals("fallback", RepoService.exportName("...", "---", "fallback"));
        assertEquals("project", RepoService.exportName("!!!", null, "  "));
        assertEquals("con-project", RepoService.exportName("CON"));
        assertEquals("nul.v2-project", RepoService.exportName("nul.v2"));
        assertTrue(RepoService.exportName("x".repeat(300)).length() <= RepoService.EXPORT_NAME_MAX);
    }

    @Test
    void updateKeepsPathActiveFlagAndNameWhenBlank() {
        Repo current = new Repo();
        current.id = 7L;
        current.name = "shop-api";
        current.exportName = "shop-api";
        current.active = false;
        when(mapper.find(7L)).thenReturn(current);

        Repo changes = new Repo();
        changes.name = " ";
        changes.exportName = "";
        changes.myRole = " 백엔드 ";
        service.update(7L, changes);

        verify(mapper).update(argThat(r -> r.id == 7L && !r.active && "shop-api".equals(r.name)
                && "shop-api".equals(r.exportName) && "백엔드".equals(r.myRole)));
    }

    @Test
    void updatingAMissingRepositoryIsNotFound() {
        assertThrows(NotFoundException.class, () -> service.update(99L, new Repo()));
    }

    private static <T> T argThat(ArgumentMatcher<T> m) {
        return ArgumentMatchers.argThat(m);
    }
}
