package com.jobhub.controller.customer;

import com.jobhub.dto.job.BookingRequestsApi.*;
import com.jobhub.entity.job.BookingDispatchEvent;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.customer.BookingRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/customers/me")
@PreAuthorize("hasRole('CUSTOMER')")
public class CustomerBookingRequestController {
    private final BookingRequestService service;
    @GetMapping("/booking-requests/policy")
    public Policy policy(@RequestParam Long optionId) {return service.policy(optionId);}
    @PostMapping("/booking-requests") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public View create(@AuthenticationPrincipal AuthenticatedUser user,@RequestHeader("Idempotency-Key") String key,
                       @Valid @RequestBody Create input) {return service.create(user.id(),key,input);}
    @GetMapping("/booking-requests/active")
    public ActivePage active(@AuthenticationPrincipal AuthenticatedUser user,@RequestParam(required=false) String cursor,
            @RequestParam(defaultValue="50") int limit) {return service.active(user.id(),cursor,limit);}
    @GetMapping("/booking-requests/batch")
    public Batch batch(@AuthenticationPrincipal AuthenticatedUser user,@RequestParam List<Long> ids) {return service.batch(user.id(),ids);}
    @GetMapping("/booking-requests/{id}")
    public View get(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {return service.get(user.id(),id);}
    /** Optional body {"extraAmount": 180.00}: total extra offered to providers this time (see extra-pay-options). */
    @PostMapping("/booking-requests/{id}/retry") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public View retry(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id,
                      @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody(required=false) Retry input) {
        return service.retry(user.id(),id,key,input==null?null:input.extraAmount());
    }
    /** Extend a paid booking by whole hours from its end; pay with the returned request's confirm endpoints. */
    @PostMapping("/bookings/{jobId}/extensions") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public View extend(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long jobId,
                       @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Extend input) {
        return service.extend(user.id(),jobId,key,input);
    }
    @GetMapping("/bookings/{jobId}/extensions")
    public List<View> extensions(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long jobId) {
        return service.extensions(user.id(),jobId);
    }
    @GetMapping("/booking-requests/{id}/extra-pay-options")
    public ExtraPayOptions extraPayOptions(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {
        return service.extraPayOptions(user.id(),id);
    }
    @PostMapping("/booking-requests/{id}/confirm")
    public Checkout confirm(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id,@Valid @RequestBody Confirm input) {
        return service.confirm(user.id(),id,input);
    }
    /** Pay with a saved Genie card. launchMode NONE: call payment/refresh; REDIRECT: open actionUrl (bank OTP). */
    @PostMapping("/booking-requests/{id}/confirm-saved-card")
    public Checkout confirmSavedCard(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id,
                                     @Valid @RequestBody SavedCardPayment input,jakarta.servlet.http.HttpServletRequest http) {
        return service.confirmSavedCard(user.id(),id,input.cardId(),payerIp(http));
    }
    /** Genie wants the payer's IPv4 address for fraud checks; behind the load balancer it is the first forwarded hop. */
    static String payerIp(jakarta.servlet.http.HttpServletRequest http) {
        String forwarded=http.getHeader("X-Forwarded-For");
        String ip=(forwarded==null||forwarded.isBlank()?http.getRemoteAddr():forwarded.split(",")[0]).trim();
        return ip.matches("[0-9]{1,3}([.][0-9]{1,3}){3}")?ip:null;
    }
    /** After the Genie payment page closes: reads the outcome from Genie now and returns the updated request. */
    @PostMapping("/booking-requests/{id}/payment/refresh")
    public View refreshPayment(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {
        return service.refreshPayment(user.id(),id);
    }
    @PostMapping("/booking-requests/{id}/confirm-wallet")
    public View confirmWallet(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {return service.confirmWallet(user.id(),id);}
    @PostMapping("/booking-requests/{id}/payment-method")
    public View changePaymentMethod(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id,
                                    @Valid @RequestBody PaymentMethodChange input) {
        return service.changePaymentMethod(user.id(),id,input.paymentMethod());
    }
    @PostMapping("/booking-requests/{id}/confirm-mock-card")
    public View confirmMockCard(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id,@Valid @RequestBody MockCard input) {
        return service.confirmMockCard(user.id(),id,input.methodId());
    }
    @PostMapping("/booking-requests/{id}/cancel")
    public View cancel(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {return service.cancel(user.id(),id);}
    @GetMapping("/booking-requests/{id}/payment-window")
    public PaymentWindow paymentWindow(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {return service.paymentWindow(user.id(),id,false);}
    @GetMapping("/bookings/{jobId}/verification-codes")
    public Codes codes(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long jobId) {return service.customerCodes(user.id(),jobId);}
    @PostMapping("/bookings/{jobId}/confirm-completion")
    public Transition confirmCompletion(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long jobId) {return service.confirmCompletion(user.id(),jobId);}
    @GetMapping("/booking-events")
    public List<BookingDispatchEvent> events(@AuthenticationPrincipal AuthenticatedUser user,@RequestParam(defaultValue="0") Long after) {
        if(after<0)throw new IllegalArgumentException("after must be nonnegative");return service.events(user.id(),after);
    }
}
