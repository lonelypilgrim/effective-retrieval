package com.acme;

import org.springframework.scheduling.annotation.Scheduled;

public class Externalized {

    @Scheduled(cron = "${job.nightly.cron}")
    public void nightly() {
    }

    @Scheduled(fixedRateString = "${rate}")
    public void polling() {
    }

    @Scheduled(fixedDelay = "${delay}")
    public void delayed() {
    }
}
