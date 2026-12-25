package com.jobhub.config;

import com.jobhub.service.customer.CustomerDocumentLifecycle;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

/** Customer document notices and (only when explicitly enabled) abandoned-upload cleanup. */
@Configuration @RequiredArgsConstructor
public class CustomerDocumentWorker {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(CustomerDocumentWorker.class);
    private final CustomerDocumentLifecycle lifecycle;
    @Value("${customer.documents.expiry-notices.enabled:true}") boolean expiryNotices = true;
    /** Destructive: off unless approved and configured (CUSTOMER_UPLOAD_CLEANUP_ENABLED=true). */
    @Value("${customer.uploads.cleanup.enabled:false}") boolean cleanup;

    @Scheduled(fixedDelayString = "${customer.documents.scan-ms:3600000}", initialDelayString = "${customer.documents.initial-delay-ms:300000}")
    public void run() {
        if (expiryNotices) {
            try { lifecycle.sendExpiryNotices(); }
            catch (RuntimeException e) { log.warn("Customer document expiry scan deferred: {}", e.getClass().getSimpleName()); }
        }
        if (cleanup) {
            try { lifecycle.cleanupAbandonedUploads(100); }
            catch (RuntimeException e) { log.warn("Customer upload cleanup deferred: {}", e.getClass().getSimpleName()); }
        }
    }
}
