package dev.logcraft.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 데이터 폴더의 접근 토큰을 빈으로 (필터·훅 설치가 쓴다) */
@Configuration
public class AccessTokenConfig {

    @Bean
    public AccessToken accessToken() {
        return AppHome.accessToken();
    }
}
