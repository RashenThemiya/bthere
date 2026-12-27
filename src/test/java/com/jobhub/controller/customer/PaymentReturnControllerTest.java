package com.jobhub.controller.customer;

import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.payments.PaymentReturnLinks;
import com.jobhub.payments.PaymentReturnLinks.Flow;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.finance.PaymentReturnService;
import com.jobhub.service.finance.PaymentReturnService.PaymentReturn;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.*;
import java.util.List;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaymentReturnControllerTest {
    static final String BASE = "https://api.example.test/api/v1/payments/genie/return";
    PaymentReturnService service = mock(PaymentReturnService.class);
    PaymentReturnLinks links = new PaymentReturnLinks(true, "", "booking-key", "https://links.example.test", "bthere", Clock.systemUTC());
    MockMvc mvc;

    MockMvc mvc(String pkgs, String sha, String ios) {
        return MockMvcBuilders.standaloneSetup(new PaymentReturnController(service, links, pkgs, sha, ios))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new com.jobhub.exception.GlobalExceptionHandler()).build();
    }
    @BeforeEach void setup() {
        mvc = mvc("", "", "");
        var user = new AuthenticatedUser(5L, "test", null, "ACTIVE", List.of("CUSTOMER"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, "unused", List.of()));
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    String token(Flow f) { String u = links.redirectUrl(BASE, f, 7L, 5L); return u.substring(u.indexOf("?r=") + 3); }

    @Test void plainReturnStillShowsTheNeutralPage() throws Exception {
        mvc.perform(get("/api/v1/payments/genie/return")).andExpect(status().isOk())
                .andExpect(content().string(containsString("Payment finished")))
                .andExpect(content().string(not(containsString("Return to BThere</a>"))))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
        mvc.perform(get("/api/v1/payments/genie/return").param("r", "forged" + "A".repeat(50)))
                .andExpect(content().string(containsString("Payment finished")));
    }

    @Test void validReturnOpensTheAppLinkWithButtonAndSchemeFallback() throws Exception {
        String t = token(Flow.BOOKING_SAVED_CARD);
        mvc.perform(get("/api/v1/payments/genie/return").param("r", t)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Booking payment finished")))
                .andExpect(content().string(containsString("href=\"https://links.example.test/pay/booking-saved-card?r=" + t + "\">Return to BThere")))
                .andExpect(content().string(containsString("bthere://pay/booking-saved-card?r=" + t)))
                .andExpect(content().string(containsString("http-equiv=\"refresh\"")))
                .andExpect(content().string(containsString("does not confirm a payment")));
        verifyNoInteractions(service);
    }

    @Test void appLinkFallbackPageNeverRedirectsAgain() throws Exception {
        mvc.perform(get("/pay/topup").param("r", token(Flow.TOPUP))).andExpect(status().isOk())
                .andExpect(content().string(containsString("bthere://pay/topup")))
                .andExpect(content().string(not(containsString("http-equiv"))));
    }

    @Test void statusIsForTheSignedInOwnerOnly() throws Exception {
        String t = token(Flow.TOPUP);
        when(service.status(5L, t)).thenReturn(new PaymentReturn("TOPUP", "SUCCEEDED", "WALLET", null, null, 7L, null, Instant.EPOCH, null, null));
        mvc.perform(get("/api/v1/payments/returns/" + t)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED")).andExpect(jsonPath("$.target").value("WALLET"))
                .andExpect(header().string("Cache-Control", "no-store"));
        when(service.status(5L, t + "x")).thenThrow(new ResourceNotFoundException("Payment return not found"));
        mvc.perform(get("/api/v1/payments/returns/" + t + "x")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/payments/returns/short")).andExpect(status().isNotFound());
    }

    @Test void associationFilesAre404UntilConfiguredThenValid() throws Exception {
        mvc.perform(get("/.well-known/assetlinks.json")).andExpect(status().isNotFound());
        mvc.perform(get("/.well-known/apple-app-site-association")).andExpect(status().isNotFound());
        String sha = String.join(":", java.util.Collections.nCopies(32, "ab"));
        var m = mvc("com.bthere.customer, bad pkg", sha, "ABCDE12345.com.bthere.customer");
        m.perform(get("/.well-known/assetlinks.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].relation[0]").value("delegate_permission/common.handle_all_urls"))
                .andExpect(jsonPath("$[0].target.package_name").value("com.bthere.customer"))
                .andExpect(jsonPath("$[0].target.sha256_cert_fingerprints[0]").value(sha.toUpperCase()))
                .andExpect(jsonPath("$.length()").value(1));
        m.perform(get("/.well-known/apple-app-site-association")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.applinks.details[0].appIDs[0]").value("ABCDE12345.com.bthere.customer"))
                .andExpect(jsonPath("$.applinks.details[0].components[0]['/']").value("/pay/*"));
    }
}
