package dev.logcraft.service;

import dev.logcraft.support.UserMessages;
import dev.logcraft.domain.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 오래 걸리는 일(작업 묶기, 문서 생성, 내보내기, 다시 요약)을 백그라운드에서 하나씩 돌린다.
 * 화면은 기다리지 않고 바로 돌아오고, 모든 화면 위쪽에 진행 상황이 보인다.
 * LLM을 동시에 여러 번 부르지 않도록 한 줄로 차례대로 실행한다.
 */
@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final int KEEP = 20;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "background-job");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong seq = new AtomicLong();
    private final Deque<Job> jobs = new ArrayDeque<>();

    /** 진행 상황을 알리는 통로 */
    public interface Progress {
        void total(int total);

        void step(String message);

        /** 단계는 그대로 두고 지금 하는 일만 바꿔 적는다 */
        void note(String message);

        /** 끝난 뒤 '결과 보기'로 갈 주소 */
        void resultUrl(String url);
    }

    public interface Work {
        String run(Progress p) throws Exception;
    }

    public static final class Job implements Progress {
        public final long id;
        public final String label;
        public final OffsetDateTime startedAt = OffsetDateTime.now();
        public volatile String status = Status.Job.QUEUED; // QUEUED / RUNNING / DONE / FAILED
        public volatile int done;
        public volatile int total;
        public volatile String message = "대기 중";
        public volatile String resultUrl;
        public volatile OffsetDateTime runningAt;
        public volatile OffsetDateTime finishedAt;

        Job(long id, String label) {
            this.id = id;
            this.label = label;
        }

        @Override
        public void total(int total) {
            this.total = total;
        }

        @Override
        public void step(String message) {
            this.done++;
            this.message = message;
        }

        @Override
        public void note(String message) {
            this.message = message;
        }

        @Override
        public void resultUrl(String url) {
            this.resultUrl = url;
        }

        public boolean isActive() {
            return Status.Job.QUEUED.equals(status) || Status.Job.RUNNING.equals(status);
        }

        /** 돌기 시작한 지 몇 분째인지 (기다리는 중이거나 끝났으면 0) */
        public long minutes() {
            OffsetDateTime since = runningAt;
            return since == null || !Status.Job.RUNNING.equals(status) ? 0 : Duration.between(since, OffsetDateTime.now()).toMinutes();
        }

        public int percent() {
            return total <= 0 ? 0 : Math.min(100, done * 100 / total);
        }
    }

    public Job submit(String label, Work work) {
        Job job = new Job(seq.incrementAndGet(), label);
        synchronized (jobs) {
            jobs.addFirst(job);
            while (jobs.size() > KEEP) jobs.removeLast();
        }
        executor.submit(() -> {
            job.runningAt = OffsetDateTime.now();
            job.message = "시작";
            job.status = Status.Job.RUNNING;
            try {
                String result = work.run(job);
                job.message = result == null ? "완료" : result;
                job.status = Status.Job.DONE;
            } catch (Exception e) {
                job.message = UserMessages.of(e);
                job.status = Status.Job.FAILED;
                log.warn("background job '{}' failed: {}", label, job.message);
            } finally {
                job.finishedAt = OffsetDateTime.now();
            }
        });
        return job;
    }

    /** 진행 중인 것과 최근 10분 안에 끝난 것 */
    public List<Job> visible() {
        OffsetDateTime cutoff = OffsetDateTime.now().minusMinutes(10);
        List<Job> out = new ArrayList<>();
        synchronized (jobs) {
            for (Job j : jobs) {
                if (j.isActive() || (j.finishedAt != null && j.finishedAt.isAfter(cutoff))) out.add(j);
            }
        }
        return out;
    }

    public boolean anyActive() {
        synchronized (jobs) {
            return jobs.stream().anyMatch(Job::isActive);
        }
    }
}
