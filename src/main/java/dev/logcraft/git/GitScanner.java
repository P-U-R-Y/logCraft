package dev.logcraft.git;

import dev.logcraft.domain.Status;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import dev.logcraft.config.AppProperties;
import dev.logcraft.domain.CommitLog;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.patch.FileHeader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;

/** JGit으로 저장소를 읽는다. git 명령을 따로 부르지 않는다. */
@Component
public class GitScanner {

    private final ExcludeMatcher exclude;
    private final ObjectMapper om;
    private final AppProperties.Diff diffProps;

    public GitScanner(ExcludeMatcher exclude, ObjectMapper om, AppProperties app) {
        this.exclude = exclude;
        this.om = om;
        this.diffProps = app.diff();
    }

    public static Repository open(String path) throws IOException {
        FileRepositoryBuilder b = new FileRepositoryBuilder().findGitDir(new File(path)).setMustExist(true);
        if (b.getGitDir() == null) throw new IOException("git 저장소가 아닙니다: " + path);
        return b.build();
    }

    /** 경로가 git 저장소인지, 작업 폴더 최상위 경로는 무엇인지 */
    public static String workTreeOf(String path) throws IOException {
        try (Repository repo = open(path)) {
            return repo.getWorkTree().getAbsolutePath();
        }
    }

    /** 본인 이메일 후보: 저장소의 git 설정(user.email)과 최근 커밋 작성자 */
    public record IdentityHints(String configEmail, Map<String, Integer> authorCounts) {}

    public static IdentityHints identityHints(String path, int maxCommits) throws IOException {
        try (Repository repo = open(path); RevWalk walk = new RevWalk(repo)) {
            String configured = repo.getConfig().getString("user", null, "email");
            Map<String, Integer> counts = new LinkedHashMap<>();
            ObjectId head = repo.resolve(Constants.HEAD);
            if (head != null) {
                walk.markStart(walk.parseCommit(head));
                int n = 0;
                for (RevCommit c : walk) {
                    String e = c.getAuthorIdent().getEmailAddress();
                    if (e != null && !e.isBlank()) counts.merge(e.toLowerCase(Locale.ROOT), 1, Integer::sum);
                    if (++n >= maxCommits) break;
                }
            }
            return new IdentityHints(configured == null ? null : configured.toLowerCase(Locale.ROOT), counts);
        }
    }

    private static final Set<String> SKIP_DIRS = Set.of("node_modules", "target", "build", "dist", "out", "bin",
            "obj", ".idea", ".gradle", ".vscode", "vendor", "__pycache__");

    /**
     * 상위 폴더 아래의 git 저장소를 찾는다 (최대 depth 단계, 최대 limit 개).
     * 저장소 안도 내려간다: 프로젝트를 모아 둔 폴더 자체가 저장소인 경우가 흔하고, 거기서 멈추면 하나만 나온다
     */
    public static List<File> findRepositories(File root, int depth, int limit) {
        List<File> out = new ArrayList<>();
        findRepositories(root, depth, limit, false, out);
        out.sort(Comparator.comparing((File f) -> f.getName().toLowerCase(Locale.ROOT)).thenComparing(File::getPath));
        return out;
    }

    private static void findRepositories(File dir, int depth, int limit, boolean inside, List<File> out) {
        if (out.size() >= limit || dir == null || !dir.isDirectory()) return;
        boolean repo = new File(dir, ".git").exists();
        if (repo) out.add(dir);
        if (depth <= 0) return;
        File[] children = dir.listFiles(File::isDirectory);
        if (children == null) return;
        for (File c : children) {
            String n = c.getName();
            if (n.startsWith(".") || n.startsWith("$") || SKIP_DIRS.contains(n.toLowerCase(Locale.ROOT))) continue;
            if ((repo || inside) && "src".equals(n)) continue; // 소스 폴더 안에는 저장소가 없다
            findRepositories(c, depth - 1, limit, repo || inside, out);
            if (out.size() >= limit) return;
        }
    }

    /** 저장소 폴더의 종류: 보통 저장소 / 다른 저장소의 서브모듈 / 같은 저장소의 다른 작업 폴더(git worktree) */
    public enum Kind { NORMAL, SUBMODULE, WORKTREE }

    /** 서브모듈·worktree 는 .git 이 폴더가 아니라 진짜 위치를 적은 파일이다 */
    public static Kind kindOf(File dir) {
        File git = new File(dir, ".git");
        if (!git.isFile()) return Kind.NORMAL;
        try {
            String link = Files.readString(git.toPath(), StandardCharsets.UTF_8).replace('\\', '/');
            return link.contains("/worktrees/") ? Kind.WORKTREE : link.contains("/modules/") ? Kind.SUBMODULE : Kind.NORMAL;
        } catch (IOException e) {
            return Kind.NORMAL;
        }
    }

    /** @param shared 다른 저장소에 이미 기록돼 새로 넣지 않은 커밋 수 */
    public record ScanResult(List<CommitLog> newCommits, Set<String> reachable, Set<String> superseded, String head, int shared) {}

    /**
     * 모든 로컬 브랜치와 원격 추적 브랜치를 훑어 본인 커밋을 찾는다.
     *
     * @param known 이미 DB에 있는 커밋 (hash → 커밋 시각)
     */
    /** @param elsewhere 다른 저장소에 이미 기록된 커밋 (같은 저장소를 두 폴더에 받아 둔 경우). 여기서는 새로 넣지 않는다 */
    public ScanResult scan(long repoId, String path, Set<String> authorEmails, LocalDate backfillFrom,
                           Map<String, OffsetDateTime> known, Set<String> elsewhere) throws IOException {
        try (Repository repo = open(path); RevWalk walk = new RevWalk(repo)) {
            List<Ref> heads = repo.getRefDatabase().getRefsByPrefix(Constants.R_HEADS);
            List<Ref> remotes = repo.getRefDatabase().getRefsByPrefix(Constants.R_REMOTES);
            List<RevCommit> tips = new ArrayList<>();
            for (Ref r : concat(heads, remotes)) {
                RevCommit tip = tipOf(walk, r);
                if (tip != null) tips.add(tip);
            }
            Ref headRef = repo.exactRef(Constants.HEAD);
            String head = headRef != null && headRef.getObjectId() != null ? headRef.getObjectId().name() : null;
            if (tips.isEmpty()) return new ScanResult(List.of(), Set.of(), Set.of(), head, 0);

            Map<String, String> branchOf = branchAttribution(repo, heads, known.keySet());

            walk.sort(RevSort.COMMIT_TIME_DESC);
            for (RevCommit t : tips) walk.markStart(t);
            // CommitTimeRevFilter 는 기준보다 이른 커밋을 만나면 거기서 끝낸다. 시계가 틀린 PC 의 커밋 하나 뒤에
            // 정상 커밋이 숨어 통째로 빠지므로, 끝까지 보면서 이른 것만 넘긴다 (6만 커밋에 1초 안쪽)
            long since = backfillFrom == null ? Long.MIN_VALUE : backfillFrom.atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
            int shared = 0;

            Set<String> reachable = new HashSet<>();
            List<CommitLog> found = new ArrayList<>();
            for (RevCommit c : walk) {
                if (c.getParentCount() > 1 || c.getCommitTime() < since) continue; // 머지 커밋 제외
                PersonIdent author = c.getAuthorIdent();
                String email = author.getEmailAddress() == null ? "" : author.getEmailAddress().toLowerCase(Locale.ROOT);
                if (!authorEmails.contains(email)) continue;
                String hash = c.getName();
                reachable.add(hash);
                if (known.containsKey(hash)) continue;
                if (elsewhere.contains(hash)) {
                    shared++;
                    continue;
                }

                CommitLog log = new CommitLog();
                log.hash = hash;
                log.repositoryId = repoId;
                log.committedAt = OffsetDateTime.ofInstant(author.getWhenAsInstant(), author.getZoneId());
                log.gitCreatedAt = OffsetDateTime.ofInstant(c.getCommitterIdent().getWhenAsInstant(), c.getCommitterIdent().getZoneId());
                log.authorEmail = email;
                log.branch = branchOf.get(hash);
                log.message = c.getFullMessage().strip();
                fillStats(repo, c, log);
                found.add(log);
            }
            walk.reset();

            Set<String> superseded = findSuperseded(repo, tips, known, reachable, backfillFrom);
            return new ScanResult(found, reachable, superseded, head, shared);
        }
    }

    /** DB에 있는데 이번 스캔에 없는 커밋 중, 어떤 브랜치에서도 닿지 않는 것 (amend·rebase로 대체됨) */
    private Set<String> findSuperseded(Repository repo, List<RevCommit> tipsFromOtherWalk, Map<String, OffsetDateTime> known,
                                       Set<String> reachable, LocalDate backfillFrom) throws IOException {
        Set<String> result = new HashSet<>();
        List<String> candidates = known.entrySet().stream()
                .filter(e -> !reachable.contains(e.getKey()))
                .filter(e -> backfillFrom == null || !e.getValue().toLocalDate().isBefore(backfillFrom))
                .map(Map.Entry::getKey)
                .limit(200)
                .toList();
        if (candidates.isEmpty()) return result;
        try (RevWalk w = new RevWalk(repo)) {
            List<RevCommit> tips = new ArrayList<>();
            for (RevCommit t : tipsFromOtherWalk) tips.add(w.parseCommit(t));
            for (String h : candidates) {
                ObjectId id = ObjectId.fromString(h);
                if (!repo.getObjectDatabase().has(id)) {
                    result.add(h);
                    continue;
                }
                RevCommit c = w.parseCommit(id);
                boolean merged = false;
                for (RevCommit tip : tips) {
                    if (w.isMergedInto(c, tip)) {
                        merged = true;
                        break;
                    }
                    w.reset();
                }
                w.reset();
                if (!merged) result.add(h);
            }
        }
        return result;
    }

    /** 새 커밋이 처음 나타나는 로컬 브랜치 이름 (로컬 브랜치만, 이미 아는 커밋은 건너뜀) */
    private Map<String, String> branchAttribution(Repository repo, List<Ref> heads, Set<String> known) throws IOException {
        Map<String, String> map = new HashMap<>();
        // 현재 브랜치를 먼저 본다
        String current = repo.getBranch();
        List<Ref> ordered = new ArrayList<>(heads);
        ordered.sort(Comparator.comparing(r -> !Repository.shortenRefName(r.getName()).equals(current)));
        for (Ref r : ordered) {
            String name = Repository.shortenRefName(r.getName());
            try (RevWalk w = new RevWalk(repo)) {
                RevCommit tip = tipOf(w, r);
                if (tip == null) continue;
                w.markStart(tip);
                int n = 0;
                for (RevCommit c : w) {
                    String h = c.getName();
                    if (known.contains(h)) break; // 이미 아는 지점부터는 볼 필요 없음
                    map.putIfAbsent(h, name);
                    if (++n > 5000) break;
                }
            }
        }
        return map;
    }

    private void fillStats(Repository repo, RevCommit c, CommitLog log) throws IOException {
        ArrayNode files = om.createArrayNode();
        int ins = 0, del = 0;
        boolean allExcluded = true;
        try (DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
            df.setRepository(repo);
            df.setDiffComparator(RawTextComparator.DEFAULT);
            df.setDetectRenames(true);
            for (DiffEntry e : diffEntries(repo, df, c)) {
                String path = pathOf(e);
                int fi = 0, fd = 0;
                FileHeader fh = df.toFileHeader(e);
                for (Edit ed : fh.toEditList()) {
                    fi += ed.getLengthB();
                    fd += ed.getLengthA();
                }
                boolean ex = exclude.excluded(path);
                if (!ex) {
                    allExcluded = false;
                    ins += fi;
                    del += fd;
                }
                files.addObject().put("path", path).put("insertions", fi).put("deletions", fd)
                        .put("change", e.getChangeType().name()).put("excluded", ex);
            }
        }
        log.files = files.toString();
        log.insertions = ins;
        log.deletions = del;
        // 바뀐 파일이 모두 제외 대상(lock 파일 등)이거나 아예 없으면 분석하지 않는다
        log.summaryStatus = (files.isEmpty() || allExcluded) ? Status.Commit.SKIPPED : Status.Commit.PENDING;
    }

    /** LLM에 넣을 diff 텍스트. 제외 파일은 이름만, 파일별·전체 길이를 자른다. */
    public String diffForAnalysis(String path, String hash) throws IOException {
        try (Repository repo = open(path); RevWalk w = new RevWalk(repo)) {
            RevCommit c = w.parseCommit(ObjectId.fromString(hash));
            StringBuilder sb = new StringBuilder();
            int total = 0;
            boolean truncated = false;
            try (DiffFormatter lister = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                lister.setRepository(repo);
                lister.setDetectRenames(true);
                for (DiffEntry e : diffEntries(repo, lister, c)) {
                    String p = pathOf(e);
                    if (exclude.excluded(p)) {
                        sb.append("--- ").append(p).append(" (분석 제외 파일, 내용 생략)\n");
                        continue;
                    }
                    if (total >= diffProps.maxTotalChars()) {
                        sb.append("--- ").append(p).append(" (길이 제한으로 생략)\n");
                        truncated = true;
                        continue;
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (DiffFormatter df = new DiffFormatter(bos)) {
                        df.setRepository(repo);
                        df.setContext(2);
                        df.format(e);
                    }
                    String text = bos.toString(StandardCharsets.UTF_8);
                    if (text.length() > diffProps.maxFileChars()) {
                        text = text.substring(0, diffProps.maxFileChars()) + "\n… (이 파일 diff 일부 생략)\n";
                        truncated = true;
                    }
                    sb.append(text);
                    total += text.length();
                }
            }
            if (truncated) sb.append("\n(참고: diff 일부가 길이 제한으로 잘렸음)\n");
            return sb.toString();
        }
    }

    private static List<DiffEntry> diffEntries(Repository repo, DiffFormatter df, RevCommit c) throws IOException {
        try (RevWalk w = new RevWalk(repo); ObjectReader reader = repo.newObjectReader()) {
            RevCommit cc = w.parseCommit(c);
            AbstractTreeIterator newTree = new CanonicalTreeParser(null, reader, cc.getTree());
            AbstractTreeIterator oldTree;
            if (cc.getParentCount() == 0) {
                oldTree = new EmptyTreeIterator();
            } else {
                RevCommit parent = w.parseCommit(cc.getParent(0));
                oldTree = new CanonicalTreeParser(null, reader, parent.getTree());
            }
            return df.scan(oldTree, newTree);
        }
    }

    private static String pathOf(DiffEntry e) {
        return e.getChangeType() == DiffEntry.ChangeType.DELETE ? e.getOldPath() : e.getNewPath();
    }

    private static RevCommit tipOf(RevWalk walk, Ref r) {
        try {
            ObjectId id = r.getPeeledObjectId() != null ? r.getPeeledObjectId() : r.getObjectId();
            return id == null ? null : walk.parseCommit(id);
        } catch (IOException e) {
            return null; // 커밋이 아닌 ref (태그 등)
        }
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> l = new ArrayList<>(a);
        l.addAll(b);
        return l;
    }
}
