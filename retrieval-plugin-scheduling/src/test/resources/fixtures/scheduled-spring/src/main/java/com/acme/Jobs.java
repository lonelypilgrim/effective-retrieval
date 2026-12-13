package com.acme;

import org.springframework.scheduling.annotation.Scheduled;

public class Jobs {

    @Scheduled(cron = "0 0 2 * * *")
    public void nightly() {
    }

    @Scheduled(fixedRate = 5000)
    public void polling() {
    }

    @Scheduled(fixedDelay = 3000, initialDelay = 1000)
    public void delayed() {
    }
}
