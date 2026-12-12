package com.teamtask.llmgw.config;

public interface ConfigVersionStore {

    int initialize(String contentJson);

    int bump(String contentJson, long updatedBy);

    void reset(int version, String contentJson);
}
