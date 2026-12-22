package dev.logcraft.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;

class AccessTokenTest {

    @Test
    void 처음에_만들고_다음에는_같은_값을_읽는다(@TempDir Path home) throws Exception {
        AccessToken a = AccessToken.load(home);
        assertThat(a.value()).hasSizeGreaterThanOrEqualTo(43).matches("[A-Za-z0-9_-]+");
        assertThat(Files.readString(home.resolve(AccessToken.FILE)).strip()).isEqualTo(a.value());
        assertThat(AccessToken.load(home).value()).isEqualTo(a.value());
        assertThat(AccessToken.load(Files.createDirectories(home.resolve("other"))).value()).isNotEqualTo(a.value());
    }

    @Test
    void 비거나_짧으면_새로_만든다(@TempDir Path home) throws Exception {
        Files.writeString(home.resolve(AccessToken.FILE), "short\n");
        assertThat(AccessToken.load(home).value()).isNotEqualTo("short").hasSizeGreaterThanOrEqualTo(43);
    }

    @Test
    void 맞는_값만_통과한다(@TempDir Path home) {
        AccessToken a = AccessToken.load(home);
        assertThat(a.matches(a.value())).isTrue();
        assertThat(a.matches(" " + a.value() + "\n")).isTrue();      // 파일에서 복사할 때 붙는 공백
        assertThat(a.matches(a.value().substring(1))).isFalse();
        assertThat(a.matches("")).isFalse();
        assertThat(a.matches(null)).isFalse();
    }

    @Test
    void 일회용_값은_한_번만_통과한다(@TempDir Path home) {
        AccessToken a = AccessToken.load(home);
        assertThat(a.redeemTicket(null)).isFalse();
        String t = a.issueTicket();
        assertThat(t).isNotEqualTo(a.value());
        assertThat(a.matches(t)).isFalse();             // 헤더·쿠키로는 쓸 수 없다
        assertThat(a.redeemTicket("다른 값")).isFalse();  // 틀린 값이 진짜를 써 버리지 않는다
        assertThat(a.redeemTicket(t)).isTrue();
        assertThat(a.redeemTicket(t)).isFalse();
        String old = a.issueTicket();
        a.issueTicket();
        assertThat(a.redeemTicket(old)).isFalse();
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void 본인만_읽을_수_있다(@TempDir Path home) throws Exception {
        AccessToken a = AccessToken.load(home);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(a.file()))).isEqualTo("rw-------");
    }
}
