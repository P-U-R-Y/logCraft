package dev.logcraft.service;

import dev.logcraft.config.AppProperties;
import dev.logcraft.config.DbRestore;
import dev.logcraft.config.RuntimeConfig;
import dev.logcraft.domain.ExportLog;
import dev.logcraft.domain.Status;
import dev.logcraft.mapper.CommitMapper;
import dev.logcraft.mapper.SettingsMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 알아서 풀리지 않았거나 사용자가 알아야 할 문제를 첫 화면 한곳에 모은다.
 * 로그나 설정 화면을 찾아가지 않아도 되게 하고, 풀리면 저절로 사라진다 (따로 지울 것이 없다).
 */
@Service
public class NoticeService {

    private final CommitMapper commits;
    private final AppProperties app;
    private final ScanService scan;
    private final BackupService backup;
    private final SettingsMapper settings;
    private final RuntimeConfig cfg;

    public NoticeService(CommitMapper commits, AppProperties app, ScanService scan, BackupService backup, SettingsMapper settings, RuntimeConfig cfg) {
        this.commits = commits;
        this.app = app;
        this.scan = scan;
        this.backup = backup;
        this.settings = settings;
        this.cfg = cfg;
    }

    /** @param link 자세히 볼 화면 */
    public record Notice(String title, String detail, String link) {}

    public List<Notice> current() {
        List<Notice> out = new ArrayList<>();
        for (Map.Entry<String, String> e : scan.problems().entrySet()) {
            out.add(new Notice("저장소 '" + e.getKey() + "' 를 읽지 못했습니다", e.getValue()
                    + ". 폴더를 옮겼거나 지웠다면 저장소 화면에서 지우고 다시 등록하세요", "/repos"));
        }
        int failed = commits.countGivenUp(app.analysis().maxRetry());
        if (failed > 0) {
            out.add(new Notice("분석하지 못한 커밋이 " + failed + "개 있습니다",
                    "여러 번 시도했지만 AI 응답을 쓸 수 없었습니다. 타임라인의 '실패한 커밋 다시 시도'로 다시 해 볼 수 있습니다", "/timeline?status=FAILED"));
        }
        if (cfg.exportConfigured()) {
            List<ExportLog> logs = settings.recentExports();
            if (!logs.isEmpty() && Status.Export.FAILED.equals(logs.get(0).status)) {
                out.add(new Notice("마지막 내보내기가 실패했습니다", logs.get(0).message
                        + (cfg.exportEnabled() ? " (알아서 다시 시도합니다)" : ""), "/settings"));
            }
        }
        if (backup.lastError() != null) {
            out.add(new Notice("DB를 백업하지 못했습니다", backup.lastError() + " (30분마다 다시 시도합니다)", "/settings"));
        }
        DbRestore.Result restored = backup.restoreResult();
        if (restored != null) {
            out.add(restored.ok()
                    ? new Notice("백업으로 되돌렸습니다", "자동 내보내기는 꺼 두었고 자동 분석은 오늘 쉽니다. 설정 화면에서 저장소와 내보내기를 확인하세요", "/settings#data")
                    : new Notice("백업으로 되돌리지 못했습니다", restored.message() + ". 원래 기록을 그대로 쓰고 있습니다", "/settings#data"));
        }
        return out;
    }
}
