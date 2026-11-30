package com.teamtask.llmgw.chat;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

@Component
public class RepairBudget {

    private final ConcurrentHashMap<String, Integer> used = new ConcurrentHashMap<>();

    public synchronized boolean tryAcquire(String key, int limit) {
        int current = used.getOrDefault(key, 0);
        if (current >= limit) {
            return false;
        }
        used.put(key, current + 1);
        return true;
    }

    public int used(String key) {
        return used.getOrDefault(key, 0);
    }

    public void clear() {
        used.clear();
    }
}