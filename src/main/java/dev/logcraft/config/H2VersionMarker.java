package dev.logcraft.config;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/** DB 를 열고 마이그레이션까지 끝나 프로그램이 다 켜지면, 이 DB 를 연 H2 버전을 적어 둔다 ({@link H2VersionGuard}) */
@Component
public class H2VersionMarker {

    @EventListener(ApplicationReadyEvent.class)
    public void ready() {
        String db = System.getProperty("logcraft.db");
        if (db != null) H2VersionGuard.opened(Path.of(db));
    }
}
