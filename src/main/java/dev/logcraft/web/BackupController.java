package dev.logcraft.web;

import dev.logcraft.service.BackupService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** DB 백업 만들기·내려받기 (설정 화면의 백업 칸) */
@Controller
public class BackupController {

    private final BackupService backup;

    public BackupController(BackupService backup) {
        this.backup = backup;
    }

    @PostMapping("/backups")
    public String createBackup(RedirectAttributes ra) {
        return Flash.act(ra, "/settings", () -> "백업을 만들었습니다: " + backup.create().name());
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
