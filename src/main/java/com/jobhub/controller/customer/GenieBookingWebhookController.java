package com.jobhub.controller.customer;

import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.service.customer.BookingRequestService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

/** Public Genie callbacks. Nothing in a webhook body is trusted: the transaction is read back from Genie. */
@RestController @RequiredArgsConstructor
public class GenieBookingWebhookController {
    private static final Logger log = LoggerFactory.getLogger(GenieBookingWebhookController.class);
    private final BookingRequestService service;
    private final GenieBookingCheckout genie;
    private final com.jobhub.service.finance.GenieTopupService topups;

    @PostMapping(value = "/api/v1/payments/genie/webhook", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> webhook(@RequestBody Map<String, Object> body,
                                        @RequestHeader(value = "X-Signature-Nonce", required = false) String nonce,
                                        @RequestHeader(value = "X-Signature-Timestamp", required = false) String timestamp,
                                        @RequestHeader(value = "X-Signature", required = false) String signature) {
        Object id = body.get("transactionId");
        if (!(id instanceof String transactionId) || transactionId.isBlank())
            throw new IllegalArgumentException("transactionId is required");
        if (signature != null && !genie.signatureValid(nonce, timestamp, signature))
            log.warn("Genie webhook signature did not match for {}; reading the transaction from Genie anyway", transactionId);
        try {
            if (topups.handles(transactionId)) topups.genieNotification(transactionId);
            else service.genieNotification(transactionId);
        } catch (ResourceNotFoundException e) {
            // Another server's order (dev and staging share the sandbox) or a deleted request: stop Genie retrying.
            log.info("Genie webhook for unknown order, transaction {}", transactionId);
        }
        return ResponseEntity.ok().build();
    }

    /** Where Genie sends the customer's browser after paying. The app closes the page and asks the server for the outcome. */
    @GetMapping(value = "/api/v1/payments/genie/return", produces = MediaType.TEXT_HTML_VALUE)
    public String returned() {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>Payment finished</title></head><body style=\"font-family:sans-serif;text-align:center;padding:48px 16px\">"
                + "<h2>Payment finished</h2><p>You can return to the app.</p></body></html>";
    }
}
