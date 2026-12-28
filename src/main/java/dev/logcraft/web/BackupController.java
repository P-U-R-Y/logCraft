package dev.logcraft.web;

import dev.logcraft.service.BackupService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** DB 백업 만들기·내려받기·되돌리기 (설정 화면의 백업 칸) */
@Controller
public class BackupController {

    private final BackupService backup;
    private final boolean demo;

    public BackupController(BackupService backup, @Value("${app.demo:false}") boolean demo) {
        this.backup = backup;
        this.demo = demo;
    }

    @PostMapping("/backups")
    public String createBackup(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> "백업을 만들었습니다: " + backup.create().name());
    }

    @PostMapping("/backups/restore")
    public String restore(@RequestParam String name, RedirectAttributes ra) {
        return Flash.act(ra, "/settings#data", () -> {
            if (demo) throw new IllegalStateException("데모는 켤 때마다 처음 상태로 돌아가 백업으로 되돌릴 수 없습니다");
            backup.reserveRestore(name);
            return "백업을 확인했습니다. 프로그램을 껐다 켜면 되돌립니다: " + name;
        });
    }

    @PostMapping("/backups/restore/cancel")
    public String cancelRestore(RedirectAttributes ra) {
        return Flash.act(ra, "/settings#data", () -> {
            backup.cancelRestore();
            return "되돌리기를 취소했습니다. 지금 기록은 그대로입니다";
        });
    }

    /** 되돌린 결과 알림을 지운다 */
    @PostMapping("/backups/restore/dismiss")
    public String dismissRestore(RedirectAttributes ra) {
        return Flash.act(ra, "/settings#data", () -> {
            backup.dismissRestoreResult();
            return null;
        });
    }

    /** 이름은 BackupService 가 형식을 확인한다 (백업 폴더 밖 파일은 내려받을 수 없음) */
    @GetMapping("/backups/{name}")
    public ResponseEntity<Resource> downloadBackup(@PathVariable String name) {
        return backup.resolve(name)
                .map(p -> ResponseEntity.ok()
                        .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                        .body((Resource) new FileSystemResource(p)))
                .orElse(ResponseEntity.notFound().build());
    }
}
