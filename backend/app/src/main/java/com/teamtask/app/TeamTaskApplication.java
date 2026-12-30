package com.teamtask.app;

import org.springframework.amqp.rabbit.annotation.EnableRabbit;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.teamtask")
@EnableScheduling
@EnableRabbit
public class TeamTaskApplication {

    public static void main(String[] args) {
        SpringApplication.run(TeamTaskApplication.class, args);
    }
}
