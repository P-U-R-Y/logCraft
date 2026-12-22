package dev.logcraft.service;

import dev.logcraft.config.AccessToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** 기본 브라우저로 화면을 연다 (Windows). 명령줄에 남으므로 주소에는 일회용 값만 넣는다 */
@Component
public class BrowserOpener {

    private static final Logger log = LoggerFactory.getLogger(BrowserOpener.class);
    private final AccessToken token;
    private final int port;

    public BrowserOpener(AccessToken token, @Value("${server.port}") int port) {
        this.token = token;
        this.port = port;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    public String oneTimeUrl() {
        return baseUrl() + "/?" + AccessToken.PARAM + "=" + token.issueTicket();
    }

    /** @return 브라우저를 여는 명령을 실행했으면 true */
    public boolean open(String url) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return false;
        try {
            new ProcessBuilder("cmd", "/c", "start", "", url).start();
            return true;
        } catch (IOException e) {
            log.info("브라우저를 자동으로 열지 못했습니다. 직접 {} 을 여세요", baseUrl());
            return false;
        }
    }
}
