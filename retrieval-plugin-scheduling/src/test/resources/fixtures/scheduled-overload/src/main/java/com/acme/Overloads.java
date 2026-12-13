package com.acme;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;

public class Overloads {

    @Scheduled(fixedRate = 1000)
    public void run() {
    }

    @Scheduled(fixedRate = 2000)
    public void run(String arg) {
    }

    @GetMapping("/ping")
    @Scheduled(cron = "0 0 3 * * *")
    public void twoHat() {
    }
}
