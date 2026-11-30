package com.teamtask.aiassistant.draft;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!test")
public class DraftExpiryJob {

    private final JdbcTemplate jdbc;

    public DraftExpiryJob(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void expire() {
        jdbc.queryForObject("SELECT ai.expire_due_drafts()", Integer.class);
    }
}
