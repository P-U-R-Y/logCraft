package dev.logcraft.config;

import dev.logcraft.config.DataFolderGuard.Access;
import dev.logcraft.config.DataFolderGuard.Report;
import dev.logcraft.llm.CliProcess;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DataFolderGuardTest {

    static final String ME = "S-1-5-21-1111111111-2222222222-3333333333-1001";

    @Nested
    class Sddl {
        @Test
        void 사용자_폴더처럼_본인_SYSTEM_관리자만이면_다른_대상_없음() {
            String sddl = "D:AI(A;OICIID;FA;;;SY)(A;OICIID;FA;;;BA)(A;OICIID;FA;;;" + ME + ")";
            assertThat(DataFolderGuard.others(sddl, ME)).isEmpty();
        }

        @Test
        void 드라이브_루트에서_물려받은_Users_Authenticated_Users_를_찾는다() {
            String sddl = "D:AI(A;OICIID;FA;;;BA)(A;OICIID;FA;;;SY)(A;OICIID;0x1200a9;;;BU)(A;ID;0x1301bf;;;AU)(A;OICIIOID;SDGXGWGR;;;AU)";
            assertThat(DataFolderGuard.others(sddl, ME)).containsExactly("S-1-5-32-545", "S-1-5-11");
            assertThat(DataFolderGuard.display(DataFolderGuard.others(sddl, ME))).containsExactly("Users", "Authenticated Users");
        }

        @Test
        void 거부_항목과_감사_항목은_열린_것으로_보지_않는다() {
            String sddl = "D:P(D;;FA;;;WD)(A;;FA;;;" + ME + ")S:(AU;FA;FA;;;WD)";
            assertThat(DataFolderGuard.others(sddl, ME)).isEmpty();
        }

        @Test
        void 다른_사용자_SID_와_CREATOR_OWNER() {
            String sddl = "D:PAI(A;OICIIO;FA;;;CO)(A;;FA;;;S-1-5-21-9-9-9-1002)(A;;FA;;;OW)";
            assertThat(DataFolderGuard.others(sddl, ME)).containsExactly("S-1-5-21-9-9-9-1002");
        }

        @Test
        void 기본_Administrator_계정은_SDDL_에서_LA_로_적힌다() {
            String sddl = "D:AI(A;OICIID;FA;;;SY)(A;OICIID;FA;;;BA)(A;OICIID;FA;;;LA)";
            assertThat(DataFolderGuard.others(sddl, "S-1-5-21-1-2-3-500")).isEmpty();
            assertThat(DataFolderGuard.others(sddl, ME)).containsExactly("LA");
        }

        @Test
        void 조건식_안의_괄호는_한_항목으로() {
            assertThat(DataFolderGuard.aces("D:(XA;;FR;;;WD;(@User.Dept == \"x\"))(A;;FA;;;SY)"))
                    .containsExactly("XA;;FR;;;WD;(@User.Dept == \"x\")", "A;;FA;;;SY");
        }

        @Test
        void 저장_파일은_경로_줄과_SDDL_줄이_번갈아() {
            String saved = ".logcraft\r\nD:PAI(A;OICI;FA;;;SY)\r\n.logcraft\\db\r\nD:AI(A;OICIID;FA;;;SY)\r\n";
            assertThat(DataFolderGuard.sddlLines(saved)).containsExactly("D:PAI(A;OICI;FA;;;SY)", "D:AI(A;OICIID;FA;;;SY)");
        }

        @Test
        void 저장_파일_인코딩_UTF16LE_BOM_있음_없음_UTF8() {
            String text = "폴더\r\nD:AI(A;;FA;;;SY)\r\n";
            byte[] le = text.getBytes(StandardCharsets.UTF_16LE);
            byte[] bom = new byte[le.length + 2];
            bom[0] = (byte) 0xff;
            bom[1] = (byte) 0xfe;
            System.arraycopy(le, 0, bom, 2, le.length);
            assertThat(DataFolderGuard.decode(le)).isEqualTo(text);
            assertThat(DataFolderGuard.decode(bom)).isEqualTo(text);
            assertThat(DataFolderGuard.decode(text.getBytes(StandardCharsets.UTF_8))).isEqualTo(text);
        }

        @Test
        void whoami_출력에서_SID() {
            assertThat(DataFolderGuard.parseWhoami("\"pc\\홍길동\",\"" + ME + "\"")).isEqualTo(ME);
            assertThat(DataFolderGuard.parseWhoami("")).isNull();
        }
    }

    @Nested
    class Sync {
        Map<String, String> none = Map.of();

        @Test
        void 폴더_이름으로() {
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\OneDrive\\data\\.logcraft", none)).isEqualTo("OneDrive");
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\OneDrive - Contoso\\logcraft", none)).isEqualTo("OneDrive");
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\Dropbox\\x", none)).isEqualTo("Dropbox");
            assertThat(DataFolderGuard.syncService("D:\\Dropbox (Personal)\\x", none)).isEqualTo("Dropbox");
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\iCloudDrive\\x", none)).isEqualTo("iCloud");
            assertThat(DataFolderGuard.syncService("G:\\My Drive\\x", none)).isEqualTo("Google Drive");
            assertThat(DataFolderGuard.syncService("G:\\내 드라이브\\x", none)).isEqualTo("Google Drive");
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\Box\\x", none)).isEqualTo("Box");
            assertThat(DataFolderGuard.syncService("/Users/a/Library/Mobile Documents/com~apple~CloudDocs/x", none)).isEqualTo("iCloud");
            assertThat(DataFolderGuard.syncService("/Users/a/Library/CloudStorage/GoogleDrive-a@x.com/x", none)).isEqualTo("Google Drive");
        }

        @Test
        void OneDrive_환경_변수가_가리키는_곳() {
            Map<String, String> env = Map.of("OneDriveCommercial", "C:\\Users\\a\\회사 문서\\");
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\회사 문서\\logcraft", env)).isEqualTo("OneDrive");
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\회사 문서2\\logcraft", env)).isNull();
        }

        @Test
        void 기본_위치와_비슷한_이름은_아님() {
            assertThat(DataFolderGuard.syncService("C:\\Users\\a\\.logcraft", none)).isNull();
            assertThat(DataFolderGuard.syncService("C:\\work\\box\\x", none)).isNull();
            assertThat(DataFolderGuard.syncService("C:\\work\\onedrive-sdk-sample\\x", none)).isNull();
            assertThat(DataFolderGuard.syncService("/home/a/dropboxer/x", none)).isNull();
        }
    }

    @Nested
    @DisabledOnOs(OS.WINDOWS)
    class Posix {
        @Test
        void 다른_사용자에게_열려_있으면_700_으로_좁히고_다음에는_그대로(@TempDir Path tmp) throws Exception {
            Path home = Files.createDirectory(tmp.resolve("home"));
            Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwxr-xr-x"));
            Report r = DataFolderGuard.protect(home);
            assertThat(r.access()).isEqualTo(Access.TIGHTENED);
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(home))).isEqualTo("rwx------");
            assertThat(DataFolderGuard.protect(home).access()).isEqualTo(Access.PRIVATE);
        }

        @Test
        void 바꾸지_않게_설정하면_확인만(@TempDir Path tmp) throws Exception {
            Path home = Files.createDirectory(tmp.resolve("home"));
            Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwxr-x---"));
            Report r = DataFolderGuard.posix(home, false, null);
            assertThat(r.access()).isEqualTo(Access.OPEN);
            assertThat(r.others()).containsExactly("같은 그룹");
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(home))).isEqualTo("rwxr-x---");
        }
    }

    /** 실제 Windows 권한으로 끝까지 (CI 의 windows-latest 에서 돈다) */
    @Nested
    @EnabledOnOs(OS.WINDOWS)
    class Windows {
        @Test
        void 사용자_폴더_안의_새_폴더는_이미_본인만_열_수_있어_바꾸지_않는다(@TempDir Path tmp) throws Exception {
            Path home = Files.createDirectory(tmp.resolve("home"));
            assertThat(DataFolderGuard.protect(home).access()).isEqualTo(Access.PRIVATE);
        }

        @Test
        void 열려_있는_폴더와_안의_파일을_좁힌다(@TempDir Path tmp) throws Exception {
            Path home = Files.createDirectory(tmp.resolve("home"));
            Path db = Files.createDirectories(home.resolve("db"));
            Files.writeString(db.resolve("logcraft.mv.db"), "x");
            icacls(home.toString(), "/grant", "*S-1-5-32-545:(OI)(CI)RX");          // 폴더: Users 읽기 (안으로 물려줌)
            icacls(db.resolve("logcraft.mv.db").toString(), "/grant", "*S-1-1-0:R"); // 파일에 직접: Everyone 읽기
            String user = DataFolderGuard.currentUserSid();
            assertThat(user).startsWith("S-1-5-");
            assertThat(DataFolderGuard.othersIn(home, user)).contains("S-1-5-32-545", "S-1-1-0");

            Report r = DataFolderGuard.protect(home);
            assertThat(r.access()).as(r.toString()).isEqualTo(Access.TIGHTENED);
            assertThat(DataFolderGuard.othersIn(home, user)).isEmpty();
            // 본인은 그대로 읽고 쓸 수 있다
            Files.writeString(db.resolve("logcraft.mv.db"), "y");
            assertThat(Files.readString(db.resolve("logcraft.mv.db"))).isEqualTo("y");
            Files.writeString(home.resolve("new.txt"), "z");
            assertThat(DataFolderGuard.othersIn(home, user)).isEmpty();
            // 다시 실행하면 바꿀 것이 없다
            assertThat(DataFolderGuard.protect(home).access()).isEqualTo(Access.PRIVATE);
        }

        /** 드라이브 바로 아래(D:\\logcraft-data 같은 곳)는 Users·Authenticated Users 권한을 물려받는다: 상속을 끊어야 한다 */
        @Test
        @EnabledIfEnvironmentVariable(named = "CI", matches = "true")
        void 드라이브_루트에서_물려받은_권한을_끊는다() throws Exception {
            Path home = Path.of(System.getenv().getOrDefault("SystemDrive", "C:") + "\\", "logcraft-it-" + System.nanoTime());
            try {
                Files.createDirectories(home.resolve("db"));
                Files.writeString(home.resolve("db").resolve("logcraft.mv.db"), "x");
                String user = DataFolderGuard.currentUserSid();
                assertThat(DataFolderGuard.othersIn(home, user)).as("드라이브 루트에서 물려받은 권한").isNotEmpty();
                Report r = DataFolderGuard.protect(home);
                assertThat(r.access()).as(r.toString()).isEqualTo(Access.TIGHTENED);
                assertThat(DataFolderGuard.othersIn(home, user)).isEmpty();
                assertThat(Files.readString(home.resolve("db").resolve("logcraft.mv.db"))).isEqualTo("x");
            } finally {
                try (var w = Files.walk(home)) {
                    for (Path p : w.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
                }
            }
        }

        @Test
        void 바꾸지_않게_설정하면_확인만(@TempDir Path tmp) throws Exception {
            Path home = Files.createDirectory(tmp.resolve("home"));
            icacls(home.toString(), "/grant", "*S-1-5-11:(OI)(CI)RX");
            Report r = DataFolderGuard.windows(home, false, null);
            assertThat(r.access()).isEqualTo(Access.OPEN);
            assertThat(r.others()).contains("Authenticated Users");
        }

        private void icacls(String... args) throws Exception {
            List<String> cmd = new ArrayList<>(List.of("icacls"));
            cmd.addAll(List.of(args));
            CliProcess.Result res = CliProcess.runNative(cmd, 20);
            assertThat(res.exit()).as(res.stdout() + res.stderr()).isZero();
        }
    }

    @Test
    void 결과가_주의를_요하는_경우() {
        Path h = Path.of("x");
        assertThat(new Report(h, Access.PRIVATE, List.of(), null, "").needsAttention()).isFalse();
        assertThat(new Report(h, Access.TIGHTENED, List.of(), null, "").needsAttention()).isFalse();
        assertThat(new Report(h, Access.OPEN, List.of("Users"), null, "").needsAttention()).isTrue();
        assertThat(new Report(h, Access.PRIVATE, List.of(), "OneDrive", "").needsAttention()).isTrue();
        assertThat(Set.of(Access.values())).hasSize(4);
    }
}
