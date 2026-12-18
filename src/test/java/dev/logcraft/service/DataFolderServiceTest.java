package dev.logcraft.service;

import dev.logcraft.config.DataFolderGuard.Access;
import dev.logcraft.config.DataFolderGuard.Report;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DataFolderServiceTest {

    static DataFolderService of(Report r) {
        return new DataFolderService() {
            @Override
            public Report report() {
                return r;
            }
        };
    }

    final Path home = Path.of("data");

    @Test
    void 문제가_없으면_경고_없음() {
        assertThat(of(new Report(home, Access.PRIVATE, List.of(), null, "")).warning()).isNull();
        assertThat(of(new Report(home, Access.TIGHTENED, List.of(), null, "Users")).warning()).isNull();
        assertThat(of(new Report(home, Access.UNKNOWN, List.of(), null, "x")).warning()).isNull();
    }

    @Test
    void 동기화_폴더면_옮기는_방법까지() {
        String w = of(new Report(home, Access.PRIVATE, List.of(), "OneDrive", "")).warning();
        assertThat(w).contains("OneDrive", "--logcraft.home=");
    }

    @Test
    void 다른_사용자에게_열려_있으면_누구인지() {
        DataFolderService s = of(new Report(home, Access.OPEN, List.of("Users", "Everyone"), null, ""));
        assertThat(s.warning()).contains("Users, Everyone");
        assertThat(s.accessText()).startsWith("다른 사용자도 열 수 있음: Users, Everyone");
    }

    @Test
    void 좁힌_경우_전에_열려_있던_대상을_보여_준다() {
        assertThat(of(new Report(home, Access.TIGHTENED, List.of(), null, "Users")).accessText()).contains("좁힘", "Users");
        assertThat(of(new Report(home, Access.PRIVATE, List.of(), null, "")).dbDir()).endsWith("db");
        assertThat(of(new Report(home, Access.TIGHTENED, List.of(), null, "")).accessState()).isEqualTo("good");
        assertThat(of(new Report(home, Access.OPEN, List.of("Users"), null, "")).accessState()).isEqualTo("bad");
        assertThat(of(new Report(home, Access.UNKNOWN, List.of(), null, "")).accessState()).isEqualTo("unknown");
    }
}
