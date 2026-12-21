package com.teamtask.common.outbox;

public interface OutboxSink {

    void append(OutboxRecord record);
}
