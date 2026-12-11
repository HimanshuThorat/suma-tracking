package com.sumasoft.tracking.elm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Step 50: every 30 minutes, removes Suma Tracking access of people whose approved last working date has passed
 * (offboarding with access removal "on the last working date").
 */
@Configuration
public class ElmScheduler {

    private static final Logger log = LoggerFactory.getLogger(ElmScheduler.class);

    private final ElmService service;
    private final TransactionTemplate tx;

    public ElmScheduler(ElmService service, PlatformTransactionManager transactionManager) {
        this.service = service;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Scheduled(initialDelay = 240_000, fixedDelay = 1_800_000)
    public void removeAccessAfterLastDay() {
        try {
            for (long[] x : service.dueForRemoval()) {
                tx.executeWithoutResult(s -> service.removeAccess(x[0], x[1], null, "Last working date passed"));
                log.info("Access removed after the last working date (exit {})", x[0]);
            }
        } catch (RuntimeException e) {
            log.warn("Scheduled access removal failed", e);
        }
    }
}
