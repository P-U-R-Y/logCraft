package dev.logcraft;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableAsync
@ConfigurationPropertiesScan
public class LogCraftApplication {
    public static void main(String[] args) {
        dev.logcraft.config.AppHome.init(); // 데이터 폴더와 DB 위치를 먼저 정한다
        SpringApplication.run(LogCraftApplication.class, args);
    }
}
