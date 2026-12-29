package dev.logcraft.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AutoStartTest {

    static AutoStart make(Path tmp, String name) throws Exception {
        Path program = Files.createDirectories(tmp.resolve(name));
        Files.writeString(program.resolve("run.bat"), "@echo off\r\n> \"%~dp0started.tmp\" echo %*\r\nmove /y \"%~dp0started.tmp\" \"%~dp0started.txt\" > nul\r\n");
        return new AutoStart(Files.createDirectories(tmp.resolve("Startup")), program, "");
    }

    @Test
    void 켜고_끄면_파일_하나만_생기고_없어진다(@TempDir Path tmp) throws Exception {
        AutoStart a = make(tmp, "logCraft");
        assertThat(a.available()).isTrue();
        assertThat(a.enabled()).isFalse();
        a.set(true);
        assertThat(a.enabled()).isTrue();
        assertThat(Files.readString(a.file())).contains("/min").contains("--app.open-browser=false").contains(AutoStart.MARK);
        a.set(false);
        try (var l = Files.list(tmp.resolve("Startup"))) {
            assertThat(l.count()).isZero();
        }
    }

    @Test
    void 프로그램_폴더를_옮기면_경로를_고치고_사용자가_만든_파일은_두어_둔다(@TempDir Path tmp) throws Exception {
        make(tmp, "old").set(true);
        AutoStart moved = make(tmp, "new");
        moved.refresh();
        assertThat(Files.readString(moved.file())).contains("new").doesNotContain("old");
        Files.writeString(moved.file(), "my own script");
        moved.refresh();
        assertThat(Files.readString(moved.file())).isEqualTo("my own script");
    }

    @Test
    void 쓸_수_없는_환경에서는_알려_준다(@TempDir Path tmp) {
        AutoStart none = new AutoStart(null, tmp, "");
        assertThat(none.available()).isFalse();
        assertThat(none.enabled()).isFalse();
        none.refresh();
        assertThatThrownBy(() -> none.set(true)).hasMessageContaining("자동 시작을 쓸 수 없습니다");
    }

    /** 실제 Windows 에서 만든 파일을 실행해 본다: 한글·공백·% 가 든 폴더에서도 run.bat 이 인자와 함께 켜지는지. 현재 폴더의 명령을 찾지 않게 한 PC 도 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @EnabledOnOs(OS.WINDOWS)
    void 만든_파일이_실제로_프로그램을_켠다(boolean noCurrentDir, @TempDir Path tmp) throws Exception {
        AutoStart a = make(tmp, "로그 크래프트 100%");
        a.set(true);
        ProcessBuilder cmd = new ProcessBuilder("cmd", "/c", a.file().toString()).inheritIO();
        cmd.environment().keySet().removeIf("NoDefaultCurrentDirectoryInExePath"::equalsIgnoreCase);
        if (noCurrentDir) cmd.environment().put("NoDefaultCurrentDirectoryInExePath", "1");
        assertThat(cmd.start().waitFor()).isZero();
        Path started = tmp.resolve("로그 크래프트 100%").resolve("started.txt");
        for (int i = 0; i < 100 && !Files.exists(started); i++) Thread.sleep(200);
        assertThat(started).exists();
        assertThat(Files.readString(started)).contains("--app.open-browser=false");
        Thread.sleep(500);   // 새 창이 폴더를 놓을 때까지
    }
}
