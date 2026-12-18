package dev.logcraft;

import dev.logcraft.config.AppHome;
import dev.logcraft.demo.DemoMode;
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
    public static void main(String[] args) throws Exception {
        // --demo: 가상 데이터로 둘러보기 (별도 폴더·포트, 실제 기록과 섞이지 않음)
        if (DemoMode.requested(args)) DemoMode.prepare();
        AppHome.init(); // 데이터 폴더와 DB 위치를 먼저 정한다
        SpringApplication.run(LogCraftApplication.class, args);
    }
}
