package com.booksy.subscription.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Month-end commission. On the 1st (Baku) it writes last month's statements and bills them; on
 * every other day it only retries statements that could not be billed yet (provider down). Both
 * are idempotent, so overlapping instances or a restart cannot double-bill.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CommissionStatementJob {

    private static final ZoneId BAKU = ZoneId.of("Asia/Baku");

    private final CommissionStatementService statements;
    private final ReferralCreditService referralCredits;

    @Scheduled(cron = "${billing.commission.cron:0 30 3 * * *}", zone = "Asia/Baku")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "commissionStatements", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            int credited = referralCredits.creditPending();
            if (credited > 0) log.info("Referral credits retried: {}", credited);
            LocalDate today = LocalDate.now(BAKU);
            if (today.getDayOfMonth() == 1) {
                var r = statements.runForMonth(YearMonth.from(today).minusMonths(1));
                log.info("Commission run: {} statements created, {} billed", r.statementsCreated(), r.invoiced());
            } else {
                int n = statements.billPending();
                if (n > 0) log.info("Commission retry: {} statements billed", n);
            }
        } catch (Exception e) {
            log.error("Commission run failed: {}", e.toString());
        }
    }
}
