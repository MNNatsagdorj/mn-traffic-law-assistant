package mn.police.assistant.qalog;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes logged questions past their retention (config
 * qa_log_retention_days, 365) once a day. Several backend instances may each
 * run it; the second run finds nothing to delete.
 */
@Component
public class QaLogPurge {

    private static final Logger log = LoggerFactory.getLogger(QaLogPurge.class);

    private final QaLogRepository qaLog;

    public QaLogPurge(QaLogRepository qaLog) {
        this.qaLog = qaLog;
    }

    @Scheduled(cron = "${app.qa-log.purge-cron:0 30 3 * * *}")
    public void purge() {
        try {
            int n = qaLog.purge();
            if (n > 0) log.info("qa_log: {} questions past retention deleted", n);
        } catch (RuntimeException e) {
            log.warn("qa_log purge failed: {}", e.getMessage());
        }
    }
}
