package dev.logcraft.config;

import dev.logcraft.llm.CliProcess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 데이터 폴더(원본 DB·백업)를 지킨다. 스프링이 뜨기 전, DB 를 열기 전에 {@link AppHome#init()} 에서 부른다.
 * <ol>
 *   <li><b>접근 권한</b> — 본인(과 SYSTEM·관리자)만 열 수 있게.
 *     macOS·Linux 는 폴더를 700 으로. Windows 는 icacls 로 권한 목록(SDDL)을 읽어, 다른 사용자·그룹에게
 *     열려 있을 때만 상속을 끊고 본인·SYSTEM·Administrators 만 남긴다. 사용자 폴더 안의 기본 위치(~/.logcraft)는
 *     원래 본인만 열 수 있어서 아무것도 바꾸지 않는다.</li>
 *   <li><b>클라우드 동기화 폴더</b> — OneDrive·Dropbox·iCloud·Google Drive·Box 안이면 알린다 (옮기는 것은 사용자가).</li>
 * </ol>
 * 권한을 바꾸지 않고 확인만 하려면 {@code -Dlogcraft.protect-data=false}.
 * 어떤 단계가 실패해도 프로그램은 그대로 뜬다: 결과는 {@link Report} 로 화면에 보여 준다.
 */
public final class DataFolderGuard {

    private static final Logger log = LoggerFactory.getLogger(DataFolderGuard.class);

    /** 접근 권한 상태 */
    public enum Access {
        /** 본인(과 SYSTEM·관리자)만 열 수 있다 */
        PRIVATE,
        /** 다른 사용자에게 열려 있던 것을 이번 실행에서 좁혔다 */
        TIGHTENED,
        /** 다른 사용자도 열 수 있다 (좁히지 못했거나 좁히지 않게 설정됨) */
        OPEN,
        /** 확인하지 못했다 (권한을 지원하지 않는 드라이브, 명령 실패 등) */
        UNKNOWN
    }

    /**
     * @param others  열 수 있는 다른 대상 (OPEN 일 때, 예: "Users", "Authenticated Users", "S-1-5-21-…")
     * @param sync    데이터 폴더가 들어 있는 동기화 서비스 이름, 없으면 null
     */
    public record Report(Path home, Access access, List<String> others, String sync, String detail) {
        public boolean needsAttention() {
            return access == Access.OPEN || sync != null;
        }
    }

    private DataFolderGuard() {}

    public static Report protect(Path home) {
        boolean change = !"false".equalsIgnoreCase(System.getProperty("logcraft.protect-data", "true"));
        String sync = syncService(home.toAbsolutePath().toString(), System.getenv());
        if (sync == null) {
            try {
                // 폴더 자체가 동기화 폴더로 이어진 링크(정션)일 수도 있다
                sync = syncService(home.toRealPath().toString(), System.getenv());
            } catch (IOException ignored) {
                // 아직 없는 폴더: 위에서 본 경로로 충분
            }
        }
        Report r;
        try {
            Files.createDirectories(home);
            if (CliProcess.WINDOWS) r = windows(home, change, sync);
            else r = posix(home, change, sync);
        } catch (Exception e) {
            r = new Report(home, Access.UNKNOWN, List.of(), sync, e.toString());
        }
        switch (r.access()) {
            case TIGHTENED -> log.info("데이터 폴더를 본인만 열 수 있게 좁혔습니다: {} (전에 열려 있던 대상: {})", home, r.detail());
            case OPEN -> log.warn("데이터 폴더를 다른 사용자도 열 수 있습니다: {} — {}", home, String.join(", ", r.others()));
            case UNKNOWN -> log.info("데이터 폴더 권한을 확인하지 못했습니다: {} ({})", home, r.detail());
            default -> { }
        }
        if (sync != null) log.warn("데이터 폴더가 {} 동기화 폴더 안에 있습니다: {} — 원본 기록이 클라우드로 올라갈 수 있습니다", sync, home);
        return r;
    }

    // ---------------------------------------------------------------- macOS · Linux

    private static final Set<PosixFilePermission> GROUP_OTHERS = Set.of(
            PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE);

    static Report posix(Path home, boolean change, String sync) throws IOException {
        if (!Files.getFileStore(home).supportsFileAttributeView("posix")) {
            return new Report(home, Access.UNKNOWN, List.of(), sync, "권한을 지원하지 않는 드라이브");
        }
        Set<PosixFilePermission> now = Files.getPosixFilePermissions(home);
        List<String> open = new ArrayList<>();
        for (PosixFilePermission p : now) if (GROUP_OTHERS.contains(p)) open.add(p.name().startsWith("GROUP") ? "같은 그룹" : "다른 사용자");
        List<String> others = open.stream().distinct().toList();
        if (others.isEmpty()) return new Report(home, Access.PRIVATE, List.of(), sync, "");
        String before = String.join(", ", others) + " (" + PosixFilePermissions.toString(now) + ")";
        if (!change) return new Report(home, Access.OPEN, others, sync, before);
        Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwx------"));
        return new Report(home, Access.TIGHTENED, List.of(), sync, before);
    }

    // ---------------------------------------------------------------- Windows

    static final String SYSTEM = "S-1-5-18";
    static final String ADMINS = "S-1-5-32-544";

    /** SDDL 약어 → SID. 늘 같은 값인 것만 (도메인마다 다른 DU·DA 등은 SID 로 적혀 나오지 않아 제거 대상에서 빠진다) */
    static final Map<String, String> ABBR = Map.ofEntries(
            Map.entry("SY", SYSTEM), Map.entry("BA", ADMINS), Map.entry("OW", "S-1-3-4"), Map.entry("CO", "S-1-3-0"),
            Map.entry("WD", "S-1-1-0"), Map.entry("AU", "S-1-5-11"), Map.entry("BU", "S-1-5-32-545"),
            Map.entry("BG", "S-1-5-32-546"), Map.entry("PU", "S-1-5-32-547"), Map.entry("IU", "S-1-5-4"),
            Map.entry("NU", "S-1-5-2"), Map.entry("AN", "S-1-5-7"), Map.entry("SU", "S-1-5-6"),
            Map.entry("NS", "S-1-5-20"), Map.entry("LS", "S-1-5-19"), Map.entry("RD", "S-1-5-32-555"),
            Map.entry("AC", "S-1-15-2-1"), Map.entry("CG", "S-1-3-1"));

    /** 화면에 보여 줄 이름 */
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("S-1-1-0", "Everyone"), Map.entry("S-1-5-11", "Authenticated Users"),
            Map.entry("S-1-5-32-545", "Users"), Map.entry("S-1-5-32-546", "Guests"),
            Map.entry("S-1-5-4", "Interactive"), Map.entry("S-1-5-2", "Network"),
            Map.entry("S-1-5-7", "Anonymous"), Map.entry("S-1-5-32-547", "Power Users"),
            Map.entry("S-1-5-32-555", "Remote Desktop Users"), Map.entry("S-1-15-2-1", "All Application Packages"),
            Map.entry("S-1-3-1", "Creator Group"), Map.entry("S-1-5-6", "Service"),
            Map.entry("S-1-5-19", "Local Service"), Map.entry("S-1-5-20", "Network Service"));

    private static final long TIMEOUT = 20;

    static Report windows(Path home, boolean change, String sync) throws IOException {
        String user = currentUserSid();
        if (user == null) return new Report(home, Access.UNKNOWN, List.of(), sync, "whoami 로 사용자 SID 를 얻지 못함");
        Set<String> before = othersIn(home, user);
        if (before.isEmpty()) return new Report(home, Access.PRIVATE, List.of(), sync, "");
        if (!change) return new Report(home, Access.OPEN, display(before), sync, "");

        // 1) 본인·SYSTEM·Administrators 를 직접(상속 아님) 먼저 준다 — 다음 단계에서 본인이 잠기는 일이 없게
        String grant = ":(OI)(CI)F";
        icacls(home.toString(), "/grant:r", "*" + user + grant, "*" + SYSTEM + grant, "*" + ADMINS + grant);
        // 2) 위 폴더에서 물려받던 권한(Users·Authenticated Users 등)을 끊는다
        icacls(home.toString(), "/inheritance:r");
        // 3) 이 폴더에 직접 적힌 다른 대상 제거
        List<String> remove = new ArrayList<>(List.of(home.toString()));
        for (String sid : before) if (sid.startsWith("S-")) { remove.add("/remove:g"); remove.add("*" + sid); }
        if (remove.size() > 1) icacls(remove.toArray(String[]::new));
        // 4) 안의 파일·폴더는 이 폴더 권한만 물려받게 (따로 적힌 권한 지우기)
        if (hasChildren(home)) icacls(home + "\\*", "/reset", "/T", "/C", "/Q"); // Path 는 * 를 받지 않아 문자열로

        Set<String> after = othersIn(home, user);
        if (after.isEmpty()) return new Report(home, Access.TIGHTENED, List.of(), sync, String.join(", ", display(before)));
        return new Report(home, Access.OPEN, display(after), sync, "좁히지 못함");
    }

    private static boolean hasChildren(Path dir) {
        try (var s = Files.list(dir)) {
            return s.findAny().isPresent();
        } catch (IOException e) {
            return false;
        }
    }

    /** 폴더와 그 안 전체의 권한 목록에서 본인·SYSTEM·관리자가 아닌 대상(SID 또는 SDDL 약어) */
    static Set<String> othersIn(Path home, String userSid) throws IOException {
        Path save = Files.createTempFile("logcraft-acl-", ".txt");
        try {
            icacls(home.toString(), "/save", save.toString(), "/T", "/C", "/Q");
            Set<String> out = new LinkedHashSet<>();
            for (String sddl : sddlLines(decode(Files.readAllBytes(save)))) out.addAll(others(sddl, userSid));
            return out;
        } finally {
            Files.deleteIfExists(save);
        }
    }

    private static void icacls(String... args) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(system32("icacls.exe"));
        cmd.addAll(List.of(args));
        CliProcess.Result r = CliProcess.runNative(cmd, TIMEOUT);
        if (!r.ok()) throw new IOException("icacls " + args[args.length > 1 ? 1 : 0] + " 실패(" + r.exit() + "): " + firstLine(r.stderr().isBlank() ? r.stdout() : r.stderr()));
    }

    private static final Pattern SID = Pattern.compile("S-1-[0-9]+(?:-[0-9]+)+");

    static String currentUserSid() {
        try {
            CliProcess.Result r = CliProcess.runNative(List.of(system32("whoami.exe"), "/user", "/fo", "csv", "/nh"), TIMEOUT);
            return r.ok() ? parseWhoami(r.stdout()) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** {@code "pc\name","S-1-5-21-…"} → 마지막 SID (이름은 콘솔 인코딩이라 쓰지 않는다) */
    static String parseWhoami(String out) {
        Matcher m = SID.matcher(out == null ? "" : out);
        String last = null;
        while (m.find()) last = m.group();
        return last;
    }

    /** PATH 에 같은 이름의 다른 프로그램이 있어도 Windows 것을 쓴다 */
    private static String system32(String exe) {
        String root = System.getenv("SystemRoot");
        if (root == null || root.isBlank()) root = "C:\\Windows";
        return Path.of(root, "System32", exe).toString();
    }

    /** icacls /save 파일은 UTF-16LE (BOM 이 있을 수도 없을 수도). 혹시 다른 형식이면 UTF-8 로 */
    static String decode(byte[] b) {
        if (b.length >= 2 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xfe) {
            return new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE);
        }
        int zeros = 0;
        for (int i = 1; i < b.length; i += 2) if (b[i] == 0) zeros++;
        if (b.length >= 2 && zeros * 2 >= b.length / 2) return new String(b, StandardCharsets.UTF_16LE);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static final Pattern DACL = Pattern.compile("^D:[A-Z]*(\\(.*\\))\\s*$");

    /** 저장 파일은 '경로 줄, SDDL 줄' 이 번갈아 나온다. SDDL 줄만 */
    static List<String> sddlLines(String saved) {
        List<String> out = new ArrayList<>();
        for (String line : saved.split("\\R")) {
            String t = line.strip();
            if (DACL.matcher(t).matches()) out.add(t);
        }
        return out;
    }

    /** 허락(A·OA·XA·ZA) 항목 가운데 본인·SYSTEM·관리자·소유자 외의 대상 */
    static Set<String> others(String sddl, String userSid) {
        Set<String> allowed = Set.of(userSid, SYSTEM, ADMINS, "S-1-3-4", "S-1-3-0");
        Set<String> out = new LinkedHashSet<>();
        for (String ace : aces(sddl)) {
            String[] f = ace.split(";", -1);
            if (f.length < 6) continue;
            String type = f[0].toUpperCase(Locale.ROOT);
            if (!(type.equals("A") || type.equals("OA") || type.equals("XA") || type.equals("ZA"))) continue;
            String rights = f[2].trim();
            if (rights.isEmpty() || rights.equalsIgnoreCase("0x0")) continue;
            String who = f[5].trim();
            String abbr = who.toUpperCase(Locale.ROOT);
            // LA: 이 PC 의 기본 Administrator 계정(…-500). 본인이 그 계정이면 SDDL 은 SID 대신 LA 로 적는다
            if (abbr.equals("LA") && userSid.endsWith("-500")) continue;
            String sid = ABBR.getOrDefault(abbr, who);
            if (!allowed.contains(sid)) out.add(sid);
        }
        return out;
    }

    /** "D:PAI(A;;FA;;;SY)(A;OICIID;0x1200a9;;;BU)" → 괄호 안 항목들 (조건식 안의 괄호는 건너뛴다) */
    static List<String> aces(String sddl) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = -1;
        for (int i = 0; i < sddl.length(); i++) {
            char c = sddl.charAt(i);
            if (c == '(') {
                if (depth++ == 0) start = i + 1;
            } else if (c == ')' && depth > 0) {
                if (--depth == 0) out.add(sddl.substring(start, i));
            }
        }
        return out;
    }

    static List<String> display(Set<String> sids) {
        return sids.stream().map(s -> NAMES.getOrDefault(s, s)).distinct().toList();
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        String t = s.strip();
        int i = t.indexOf('\n');
        return i < 0 ? t : t.substring(0, i).strip();
    }

    // ---------------------------------------------------------------- 동기화 폴더

    /**
     * 경로가 클라우드 동기화 폴더 안이면 서비스 이름, 아니면 null.
     * 폴더 이름으로 보고(OneDrive, "OneDrive - 회사", Dropbox, iCloudDrive, Google Drive …),
     * Windows 는 OneDrive 가 알려 주는 환경 변수(OneDrive, OneDriveCommercial, OneDriveConsumer)도 본다.
     * 경로는 문자열로 받아 \ 와 / 를 모두 구분자로 본다 (어느 OS 에서도 같은 결과로 시험할 수 있게).
     */
    static String syncService(String path, Map<String, String> env) {
        if (path == null || path.isBlank()) return null;
        String norm = path.replace('\\', '/');
        String lower = norm.toLowerCase(Locale.ROOT);
        for (String key : List.of("OneDrive", "OneDriveCommercial", "OneDriveConsumer")) {
            String v = env.get(key);
            if (v == null || v.isBlank()) continue;
            String root = v.replace('\\', '/').toLowerCase(Locale.ROOT).replaceAll("/+$", "");
            if (lower.equals(root) || lower.startsWith(root + "/")) return "OneDrive";
        }
        if (lower.contains("/library/mobile documents/")) return "iCloud";
        String[] parts = norm.split("/");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].strip();
            String l = p.toLowerCase(Locale.ROOT);
            if (l.equals("onedrive") || l.startsWith("onedrive - ")) return "OneDrive";
            if (l.equals("dropbox") || l.startsWith("dropbox (")) return "Dropbox";
            if (l.equals("icloud drive") || l.equals("iclouddrive")) return "iCloud";
            if (l.equals("google drive") || l.equals("googledrive") || l.equals("my drive") || p.equals("내 드라이브")) return "Google Drive";
            if (p.equals("Box") || p.equals("Box Sync")) return "Box"; // 흔한 낱말이라 Box Drive 가 만드는 이름 그대로만
            // macOS: ~/Library/CloudStorage/<서비스>-<계정>
            if (l.equals("cloudstorage") && i > 0 && parts[i - 1].equalsIgnoreCase("library") && i + 1 < parts.length) {
                String svc = parts[i + 1].toLowerCase(Locale.ROOT);
                if (svc.startsWith("onedrive")) return "OneDrive";
                if (svc.startsWith("dropbox")) return "Dropbox";
                if (svc.startsWith("googledrive")) return "Google Drive";
                if (svc.startsWith("box")) return "Box";
                return "클라우드";
            }
        }
        return null;
    }
}
