package com.acme;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;

public class MultiJob {

    @Schedules({
            @Scheduled(cron = "0 0 1 * * *"),
            @Scheduled(fixedRate = 7000)
    })
    public void container() {
    }

    @Scheduled(fixedRate = 1)
    @Scheduled(fixedRate = 2)
    @Scheduled(fixedRate = 3)
    @Scheduled(fixedRate = 4)
    @Scheduled(fixedRate = 5)
    @Scheduled(fixedRate = 6)
    @Scheduled(fixedRate = 7)
    @Scheduled(fixedRate = 8)
    @Scheduled(fixedRate = 9)
    public void stacked() {
    }
}
