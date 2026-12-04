package com.teamtask.llmgw.chat;

import org.springframework.stereotype.Component;

public interface Sleeper {
    void sleep(long millis);
}

@Component
class DefaultSleeper implements Sleeper {
    @Override
    public void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}