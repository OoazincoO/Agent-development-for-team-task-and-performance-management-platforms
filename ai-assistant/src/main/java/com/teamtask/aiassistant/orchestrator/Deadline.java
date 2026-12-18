package com.teamtask.aiassistant.orchestrator;

import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

public final class Deadline {

    private final Clock clock;
    private final Instant deadline;

    private Deadline(Clock clock, Instant deadline) {
        this.clock = clock;
        this.deadline = deadline;
    }

    public static Deadline after(Clock clock, Duration budget) {
        return new Deadline(clock, clock.instant().plus(budget));
    }

    public Instant instant() {
        return deadline;
    }

    public Duration remaining() {
        Duration left = Duration.between(clock.instant(), deadline);
        if (left.isNegative() || left.isZero()) {
            throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
        }
        return left;
    }

    public boolean expired() {
        return !clock.instant().isBefore(deadline);
    }
}
