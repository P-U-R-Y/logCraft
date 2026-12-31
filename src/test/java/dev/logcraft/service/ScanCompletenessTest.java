package dev.logcraft.service;

import dev.logcraft.domain.CommitLog;
import dev.logcraft.domain.Repo;
import dev.logcraft.mapper.RepoMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** 스캔은 있는 커밋을 빠뜨리지 않고, 이미 만든 기록을 지우지 않는다. 실제 git 저장소와 실제 DB 로 확인한다 */
class ScanCompletenessTest extends ScanFixture {

    long register(String name, Path path, LocalDate since) {
        Repo r = new Repo();
        r.name = r.exportName = name;
        r.localPath = path.toString();
        r.backfillFrom = since;
        session.getMapper(RepoMapper.class).insert(r);
        return r.id;
    }

    String status(String hash) {
        CommitLog c = commits.find(hash);
        return "%d/%s/%s".formatted(c.repositoryId, c.summaryStatus, c.workItemId);
    }

    @Test
    @DisplayName("같은 저장소를 두 폴더에 받아 둘 다 등록해도 작업 연결과 분석이 그대로다")
    void sameCommitsInTwoRepositories() throws Exception {
        String h1 = commit("feat: 결제", "a.txt"), h2 = commit("feat: 결제 확인", "b.txt");
        scan.scan(repoId);
        long item = itemOf("결제", h1, h2);
        Path copy = tmp.resolve("copy");
        ExportFlowTest.git(tmp, "clone", "-q", work.toString(), copy.toString());
        long other = register("copy", copy, null);

        for (int i = 0; i < 3; i++) {
            ScanService.ScanSummary s = scan.scan(other);
            assertThat(s.added()).isZero();
            assertThat(s.message()).contains("다른 저장소에 이미 있는 커밋 3개");
            assertThat(scan.scan(repoId).added()).isZero();
        }
        assertThat(status(h1)).isEqualTo(repoId + "/DONE/" + item);
        assertThat(status(h2)).isEqualTo(repoId + "/DONE/" + item);

        // 두 번째 폴더에만 있는 커밋은 그쪽 기록으로 들어간다
        ExportFlowTest.git(copy, "-c", "user.name=me", "-c", "user.email=me@example.com", "commit", "-q", "--allow-empty", "-m", "feat: 여기만");
        String only = ExportFlowTest.git(copy, "rev-parse", "HEAD").trim();
        assertThat(scan.scan(other).added()).isEqualTo(1);
        assertThat(commits.find(only).repositoryId).isEqualTo(other);
    }

    @Test
    @DisplayName("먼저 기록한 저장소에서 브랜치를 지우면, 아직 갖고 있는 저장소가 분석까지 이어받는다")
    void theOtherRepositoryTakesOver() throws Exception {
        String h = commit("feat: 실험", "a.txt");
        scan.scan(repoId);
        new JdbcTemplate(ds).update("UPDATE commit_log SET summary_status = 'DONE', summary = '요약', analyzed_at = CURRENT_TIMESTAMP WHERE hash = ?", h);
        Path copy = tmp.resolve("copy");
        ExportFlowTest.git(tmp, "clone", "-q", work.toString(), copy.toString());
        long other = register("copy", copy, null);
        scan.scan(other);

        git("checkout", "-q", "main");
        git("branch", "-q", "-D", "feat");
        scan.scan(repoId);
        assertThat(status(h)).isEqualTo(repoId + "/SUPERSEDED/null");
        assertThat(scan.scan(other).added()).isEqualTo(1);
        assertThat(status(h)).isEqualTo(other + "/DONE/null");
        assertThat(commits.find(h).summary).isEqualTo("요약");
    }

    @Test
    @DisplayName("시계가 틀린 PC 의 커밋 뒤에 있는 커밋도 빠뜨리지 않고, 기준일 전의 커밋은 넣지 않는다")
    void commitsBehindAWrongClock() throws Exception {
        Path w = Files.createDirectories(tmp.resolve("skew"));
        ExportFlowTest.git(w, "init", "-q", "-b", "main");
        for (String[] c : new String[][]{{"last year", "2025-06-01"}, {"this year", "2026-05-22"}, {"wrong clock", "2001-01-01"}}) {
            Files.writeString(w.resolve("f.txt"), c[0]);
            ExportFlowTest.git(w, "add", "-A");
            ProcessBuilder pb = new ProcessBuilder("git", "-c", "user.name=me", "-c", "user.email=me@example.com", "commit", "-q", "-m", c[0]).directory(w.toFile()).inheritIO();
            pb.environment().put("GIT_COMMITTER_DATE", c[1] + "T10:00:00+09:00");
            pb.environment().put("GIT_AUTHOR_DATE", c[1] + "T10:00:00+09:00");
            assertThat(pb.start().waitFor()).isZero();
        }
        long id = register("skew", w, LocalDate.of(2026, 1, 1));
        assertThat(scan.scan(id).added()).isEqualTo(1);
        assertThat(commits.search(id, null, null, null, null, null, null, 10, 0)).extracting(CommitLog::firstLine).containsExactly("this year");
    }

    @Test
    @DisplayName("라이브러리 파일만 바꾼 커밋도 분석하고, 바뀐 파일이 없는 커밋만 넘긴다")
    void libraryOnlyCommits() throws Exception {
        String jar = commit("chore: driver 42.7.15", "driver.jar"), lock = commit("chore: audit", "package-lock.json");
        git("commit", "-q", "--allow-empty", "-m", "trigger ci");
        String empty = git("rev-parse", "HEAD").trim();
        scan.scan(repoId);
        assertThat(status(jar)).endsWith("/PENDING/null");
        assertThat(status(lock)).endsWith("/PENDING/null");
        assertThat(status(empty)).endsWith("/SKIPPED/null");
    }

    @Test
    @DisplayName("같은 시각의 커밋이 많아도 쪽을 넘기며 모두 한 번씩 보인다")
    void pagesShowEveryCommitOnce() {
        JdbcTemplate db = new JdbcTemplate(ds);
        for (int i = 0; i < 95; i++) {
            db.update("INSERT INTO commit_log (hash, repository_id, committed_at, author_email, message) VALUES (?, ?, TIMESTAMP WITH TIME ZONE '2026-11-01 10:00:00+09:00', 'me@example.com', 'm')",
                    "%040x".formatted(i * 7919L % 95 + 1), repoId);
        }
        Set<String> seen = new HashSet<>();
        for (int offset = 0; offset < 95; offset += 30) {
            commits.search(repoId, null, null, null, null, null, null, 30, offset).forEach(c -> seen.add(c.hash));
        }
        assertThat(seen).hasSize(95);
    }
}
