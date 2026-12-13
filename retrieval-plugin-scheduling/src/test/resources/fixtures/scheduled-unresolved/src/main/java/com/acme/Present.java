package com.acme;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * The declaring class IS present (indexed as {@code java.class}); the ladder tier where the method
 * signature cannot be matched but the class can resolves to an INFERRED {@code java.class} fallback
 * (driven precisely with synthetic artifact lists in {@code SchedulingRunsLadderTest}).
 */
public class Present {

    @Scheduled(cron = "0 0 4 * * *")
    public void run() {
    }
}
