package dev.logcraft.service;

import dev.logcraft.config.AppHome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Windows 에 로그인하면 logCraft 가 작은 창(최소화)으로 켜지게 한다. 사용자가 켤 때만, 자기 계정의 '시작프로그램' 폴더에
 * 내용을 읽을 수 있는 .cmd 파일 하나를 둔다. 레지스트리·작업 스케줄러·관리자 권한은 쓰지 않아 파일만 지우면 끝난다.
 */
@Service
public class AutoStart {

    private static final Logger log = LoggerFactory.getLogger(AutoStart.class);
    static final String MARK = "rem made by logCraft (Settings - start with Windows). Delete this file to turn it off.";

    private final Path folder;
    private final Path program;
    private final String extraArgs;

    @Autowired
    public AutoStart(@Value("${app.demo:false}") boolean demo) {
        this(demo ? null : startupFolder(), Path.of("").toAbsolutePath(), homeArgument());
    }

    /** @param folder 시작프로그램 폴더. 쓸 수 없는 환경이면 null */
    AutoStart(Path folder, Path program, String extraArgs) {
        this.folder = folder;
        this.program = program;
        this.extraArgs = extraArgs;
    }

    private static Path startupFolder() {
        String appData = System.getenv("APPDATA");
        if (!System.getProperty("os.name", "").toLowerCase().contains("win") || appData == null || appData.isBlank()) return null;
        return Path.of(appData, "Microsoft", "Windows", "Start Menu", "Programs", "Startup");
    }

    /** 데이터 폴더를 따로 정해 쓰고 있으면 자동 시작에서도 같은 폴더를 쓰게 */
    private static String homeArgument() {
        Path home = AppHome.home().toAbsolutePath();
        return home.equals(Path.of(System.getProperty("user.home"), ".logcraft").toAbsolutePath()) ? "" : " \"--logcraft.home=" + escape(home) + "\"";
    }

    /** 배치 파일에서 % 는 변수 표시라 두 번 쓴다 */
    private static String escape(Path p) {
        return p.toString().replace("%", "%%");
    }

    public boolean available() {
        return folder != null && Files.isDirectory(folder) && Files.exists(program.resolve("run.bat"));
    }

    Path file() {
        return folder.resolve("logCraft.cmd");
    }

    public boolean enabled() {
        return available() && Files.exists(file());
    }

    String content() {
        return String.join("\r\n", "@echo off", MARK, "chcp 65001 > nul", "cd /d \"" + escape(program) + "\"",
                // .\\ 를 붙인다: 현재 폴더의 명령을 찾지 않게 한 PC(NoDefaultCurrentDirectoryInExePath)에서도 켜지게
                "start \"logCraft\" /min cmd /c .\\run.bat --app.open-browser=false" + extraArgs, "");
    }

    public void set(boolean on) throws IOException {
        if (!available()) throw new IllegalStateException("이 환경에서는 자동 시작을 쓸 수 없습니다 (Windows 에서 run.bat 으로 켠 경우만)");
        if (on) Files.writeString(file(), content(), StandardCharsets.UTF_8);
        else Files.deleteIfExists(file());
    }

    /** 프로그램 폴더를 옮겼으면 시작 파일의 경로를 새 위치로 고친다. 켜 두지 않았거나 사용자가 고친 파일이면 두어 둔다 */
    public void refresh() {
        try {
            if (!enabled()) return;
            String now = Files.readString(file(), StandardCharsets.UTF_8);
            if (now.contains(MARK) && !now.equals(content())) set(true);
        } catch (IOException e) {
            log.warn("자동 시작 파일을 확인하지 못했습니다: {}", e.getMessage());
        }
    }
}
