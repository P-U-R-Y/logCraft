package dev.logcraft.config;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.util.ContextInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.mock.env.MockEnvironment;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Windows 실행 창을 클릭하면 창에 쓰는 동작이 풀릴 때까지 막힌다.
 * 그동안에도 일은 계속되고, 로그는 파일에 바로 남아야 한다.
 */
class FrozenConsoleTest {

    @TempDir Path dir;
    final PrintStream original = System.out;
    final CountDownLatch released = new CountDownLatch(1);
    final CountDownLatch blocked = new CountDownLatch(1);
    final LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());

    @AfterEach
    void restore() throws Exception {
        released.countDown();
        System.setOut(original);
        System.clearProperty("LOG_FILE");
        logging.cleanUp();
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        context.reset();                               // 로그 파일을 닫는다 (Windows 는 열린 파일을 지우지 못한다)
        new ContextInitializer(context).autoConfig();  // 처음 설정으로. reset 만 하면 DEBUG 가 켜진 채 다음 시험으로 넘어간다
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void workGoesOnAndTheFileStillGetsEverything() throws Exception {
        Path file = dir.resolve("logcraft.log");
        MockEnvironment env = new MockEnvironment().withProperty("logging.file.name", file.toString());
        LogFile logFile = LogFile.get(env);
        logFile.applyToSystemProperties();
        logging.cleanUp();
        logging.beforeInitialize();
        logging.initialize(new LoggingInitializationContext(env), "classpath:logback-spring.xml", logFile);
        System.setOut(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                blocked.countDown();
                try {
                    released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, true));

        Logger log = LoggerFactory.getLogger("dev.logcraft.test");
        log.info("첫 줄");
        assertThat(blocked.await(5, TimeUnit.SECONDS)).as("창에 쓰는 스레드가 막혔다").isTrue();
        for (int i = 0; i < 3000; i++) log.info("문서 {}", i);          // 창에 쓸 줄이 다 차고도 남게
        LoggerFactory.getLogger("logcraft.console").info("token=abc");

        assertThat(Files.readString(file)).contains("첫 줄", "문서 0", "문서 2999").doesNotContain("token=abc");
    }
}
