package com.teamtask.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.teamtask")
@EnableScheduling
public class TeamTaskApplication {

    public static void main(String[] args) {
        SpringApplication.run(TeamTaskApplication.class, args);
    }
}
