package com.teamtask.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.teamtask")
public class TeamTaskApplication {

    public static void main(String[] args) {
        SpringApplication.run(TeamTaskApplication.class, args);
    }
}
