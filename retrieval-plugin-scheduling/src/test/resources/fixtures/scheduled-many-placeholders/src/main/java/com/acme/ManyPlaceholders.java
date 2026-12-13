package com.acme;

import org.springframework.scheduling.annotation.Scheduled;

/** 12 placeholder {@code @Scheduled} methods → 12 {@code scheduling.cron_placeholder_unresolved} events,
 * which the budget MUST sample down to exactly 10. */
public class ManyPlaceholders {

    @Scheduled(cron = "${c01}") public void p01() {}
    @Scheduled(cron = "${c02}") public void p02() {}
    @Scheduled(cron = "${c03}") public void p03() {}
    @Scheduled(cron = "${c04}") public void p04() {}
    @Scheduled(cron = "${c05}") public void p05() {}
    @Scheduled(cron = "${c06}") public void p06() {}
    @Scheduled(cron = "${c07}") public void p07() {}
    @Scheduled(cron = "${c08}") public void p08() {}
    @Scheduled(cron = "${c09}") public void p09() {}
    @Scheduled(cron = "${c10}") public void p10() {}
    @Scheduled(cron = "${c11}") public void p11() {}
    @Scheduled(cron = "${c12}") public void p12() {}
}
