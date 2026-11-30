package com.teamtask.common.id;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SnowflakeIdGeneratorTest {

    @Test
    void idsArePositiveAndIncreasing() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1);
        long previous = 0;
        for (int i = 0; i < 1000; i++) {
            long id = generator.next();
            assertTrue(id > previous);
            previous = id;
        }
    }
}
