package dev.logcraft.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.io.support.SpringFactoriesLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class H2VersionGuardTest {

    @Test
    void 고정한_H2_버전이_바뀌면_실패한다() {
        // Dependabot 이나 손으로 h2.version 을 바꾸면 여기서 멈춘다: 데이터 옮기는 절차 없이 올라가지 않게
        assertThat(H2VersionGuard.current())
                .as("H2 를 올리려면 기존 DB 를 옮기는 방법을 정하고 H2VersionGuard.EXPECTED 를 함께 바꾸세요")
                .isEqualTo(H2VersionGuard.EXPECTED);
    }

    static Path db(Path home) throws Exception {
        Path base = Files.createDirectories(home.resolve("db")).resolve("logcraft");
        Files.writeString(base.resolveSibling("logcraft.mv.db"), "원본");
        Files.writeString(base.resolveSibling("logcraft.trace.db"), "추적");
        return base;
    }

    @Test
    void 새_DB_나_표시가_없는_예전_DB_는_복사하지_않고_다_켜진_뒤_표시한다(@TempDir Path home) throws Exception {
        Path base = home.resolve("db").resolve("logcraft");
        assertThat(H2VersionGuard.beforeOpen(home, base, "2.3.232").copiedTo()).isNull();   // DB 파일 없음
        base = db(home);
        assertThat(H2VersionGuard.beforeOpen(home, base, "2.3.232").copiedTo()).isNull();   // 표시 없음 (1.9.0 이하)
        H2VersionGuard.opened(base);
        assertThat(H2VersionGuard.lastOpened(base)).isEqualTo(H2VersionGuard.current());
        assertThat(H2VersionGuard.beforeOpen(home, base, H2VersionGuard.current()).changed()).isFalse();
    }

    @Test
    void 버전이_바뀌면_열기_전에_원본을_한_번만_복사한다(@TempDir Path home) throws Exception {
        Path base = db(home);
        Files.writeString(base.resolveSibling(H2VersionGuard.MARKER), "2.3.232\n");
        H2VersionGuard.Result r = H2VersionGuard.beforeOpen(home, base, "2.4.240");
        assertThat(r.changed()).isTrue();
        assertThat(r.copiedTo()).isEqualTo(home.resolve("backup").resolve("h2-2.3.232-to-2.4.240"));
        assertThat(Files.readString(r.copiedTo().resolve("logcraft.mv.db"))).isEqualTo("원본");
        assertThat(r.copiedTo().resolve("logcraft.trace.db")).exists();
        assertThat(Files.readString(r.copiedTo().resolve("README.txt"))).contains("2.3.232", "2.4.240");

        // 열지 못해 다시 시작해도 처음 복사본을 덮어쓰지 않는다
        Files.writeString(base.resolveSibling("logcraft.mv.db"), "바뀐 내용");
        H2VersionGuard.beforeOpen(home, base, "2.4.240");
        assertThat(Files.readString(r.copiedTo().resolve("logcraft.mv.db"))).isEqualTo("원본");
    }

    @Test
    void 복사하지_못하면_DB_를_열지_않고_멈춘다(@TempDir Path home) throws Exception {
        Path base = db(home);
        Files.writeString(base.resolveSibling(H2VersionGuard.MARKER), "2.3.232");
        Files.writeString(home.resolve("backup"), "폴더가 아닌 파일");   // 복사할 자리를 만들 수 없게
        assertThatThrownBy(() -> H2VersionGuard.beforeOpen(home, base, "2.4.240"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("시작을 멈췄습니다");
    }

    @Test
    void 열지_못한_원인을_찾아_되돌리는_방법을_보여_준다() {
        H2VersionFailureAnalyzer a = new H2VersionFailureAnalyzer();
        SQLException h2 = new SQLException("Unsupported database file version or invalid file header in file \"x.mv.db\"", "90048", 90048);
        FailureAnalysis f = a.analyze(new RuntimeException("Failed to initialize dataSource", new IllegalStateException("wrap", h2)));
        assertThat(f).isNotNull();
        assertThat(f.getDescription()).contains("열 수 없습니다", "Unsupported database file version");
        assertThat(f.getAction()).contains("데이터는 지워지지 않았습니다", "git checkout");
        assertThat(a.analyze(new RuntimeException("Port 18080 was already in use"))).isNull();
    }

    @Test
    void 스프링이_찾을_수_있게_등록돼_있다() {
        // 다른 분석기는 생성자 인자가 필요해 여기서 못 만든다: 그런 것은 건너뛰고 우리 것만 확인
        assertThat(SpringFactoriesLoader.forDefaultResourceLocation().load(FailureAnalyzer.class, (type, name, ex) -> { }))
                .anyMatch(H2VersionFailureAnalyzer.class::isInstance);
    }
}
