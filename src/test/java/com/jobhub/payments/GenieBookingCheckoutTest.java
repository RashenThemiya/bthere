package com.jobhub.payments;

import com.jobhub.dto.job.BookingRequestsApi.Checkout;
import com.jobhub.entity.finance.PaymentGatewaySettings;
import com.jobhub.entity.job.BookingRequest;
import com.jobhub.entity.job.Job;
import com.jobhub.exception.PaymentUnavailableException;
import com.jobhub.repository.finance.PaymentGatewaySettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.math.BigDecimal;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GenieBookingCheckoutTest {
    static final String KEY = "test-api-key";
    PaymentGatewaySettingsRepository settings = mock(PaymentGatewaySettingsRepository.class);
    MockRestServiceServer server;
    RestClient client;
    BookingRequest request;
    Job job;

    @BeforeEach void setup() {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = builder.build();
        select("GENIE");
        request = new BookingRequest(); request.setRequestId(7L); request.setPaymentOrderId("BR-order-1");
        job = new Job(); job.setCurrencyCode("LKR"); job.setExpectedAmount(new BigDecimal("1250.50"));
    }
    void select(String provider) {
        var s = new PaymentGatewaySettings(); s.setProvider(provider);
        when(settings.findById(1L)).thenReturn(Optional.of(s));
    }
    GenieBookingCheckout genie(boolean sandbox) {
        return new GenieBookingCheckout(settings, client, true, sandbox, KEY,
                "https://api.example.test/api/v1/payments/genie/webhook", "https://api.example.test/api/v1/payments/genie/return");
    }

    @Test void createsSandboxTransactionInCentsAndReturnsRedirectCheckout() {
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/v2/transactions")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", KEY))
                .andExpect(jsonPath("$.amount").value(125050)).andExpect(jsonPath("$.currency").value("LKR"))
                .andExpect(jsonPath("$.localId").value("BR-order-1")).andExpect(jsonPath("$.customerReference").value("BOOKING-7"))
                .andExpect(jsonPath("$.webhook").value("https://api.example.test/api/v1/payments/genie/webhook"))
                .andExpect(jsonPath("$.redirectUrl").value("https://api.example.test/api/v1/payments/genie/return"))
                .andExpect(jsonPath("$.expires").exists())
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"id":"tx-1","state":"INITIATED","amount":125050,"currency":"LKR","localId":"BR-order-1",
                         "url":"https://transaction.uat.geniebiz.lk/tx-1?t=abc","merchantId":"m","history":[]}"""));
        Checkout c = genie(true).checkout(request, job);
        assertThat(c.actionUrl()).isEqualTo("https://transaction.uat.geniebiz.lk/tx-1?t=abc");
        assertThat(c.fields()).containsEntry("transactionId", "tx-1");
        assertThat(c.provider()).isEqualTo("GENIE"); assertThat(c.launchMode()).isEqualTo(Checkout.REDIRECT);
        assertThat(c.returnUrl()).endsWith("/genie/return"); assertThat(c.status()).isEqualTo("PAYMENT_PENDING");
        assertThat(genie(true).fundingMode()).isEqualTo("GENIE_SANDBOX");
        assertThat(genie(false).fundingMode()).isEqualTo("GENIE");
        server.verify();
    }

    @Test void gatewayErrorOrMismatchedEchoIsUnavailable() {
        server.expect(requestTo("https://api.geniebiz.lk/public/v2/transactions")).andRespond(withServerError());
        assertThatThrownBy(() -> genie(false).checkout(request, job)).isInstanceOf(PaymentUnavailableException.class);
        server.reset();
        server.expect(requestTo("https://api.geniebiz.lk/public/v2/transactions")).andRespond(withSuccess("""
                {"id":"tx-1","amount":999,"currency":"LKR","localId":"BR-order-1","url":"https://x"}""", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> genie(false).checkout(request, job)).isInstanceOf(PaymentUnavailableException.class);
    }

    @Test void checkoutNeedsSelectionAndCompleteSettings() {
        select("PAYHERE");
        assertThatThrownBy(() -> genie(true).checkout(request, job)).isInstanceOf(PaymentUnavailableException.class);
        select("GENIE");
        var noKey = new GenieBookingCheckout(settings, client, true, true, "", "https://a/w", "https://a/r");
        assertThat(noKey.configured()).isFalse();
        var plainHttp = new GenieBookingCheckout(settings, client, true, true, KEY, "http://a/w", "https://a/r");
        assertThat(plainHttp.configured()).isFalse();
        var disabled = new GenieBookingCheckout(settings, client, false, true, KEY, "https://a/w", "https://a/r");
        assertThatThrownBy(disabled::requireReady).isInstanceOf(PaymentUnavailableException.class);
        job.setExpectedAmount(new BigDecimal("10.005"));
        assertThatThrownBy(() -> genie(true).checkout(request, job)).isInstanceOf(ArithmeticException.class);
    }

    @Test void fetchReadsTransactionWithApiKeyAndRejectsOddIds() {
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/transactions/tx-1")).andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", KEY))
                .andRespond(withSuccess("""
                        {"id":"tx-1","state":"CONFIRMED","amount":125050,"currency":"LKR","localId":"BR-order-1","provider":"card_payments"}""",
                        MediaType.APPLICATION_JSON));
        var tx = genie(true).fetch("tx-1");
        assertThat(tx.state()).isEqualTo("CONFIRMED"); assertThat(tx.amountDecimal()).isEqualByComparingTo("1250.50");
        assertThatIllegalArgumentException().isThrownBy(() -> genie(true).fetch("../admin"));
        server.verify();
    }

    @Test void expiryFitsGenieLimit() {
        assertThat(GenieBookingCheckout.expiry(java.time.Instant.parse("2026-12-08T10:00:00.123456789Z")))
                .isEqualTo("2026-12-08T10:15:00.123Z").hasSize(24);
    }
    @Test void statesMapToSharedNoticeCodes() {
        assertThat(GenieBookingCheckout.statusCode("CONFIRMED")).isEqualTo("2");
        assertThat(GenieBookingCheckout.statusCode("INITIATED")).isEqualTo("0");
        assertThat(GenieBookingCheckout.statusCode("QR_CODE_GENERATED")).isEqualTo("0");
        assertThat(GenieBookingCheckout.statusCode("CANCELLED")).isEqualTo("-1");
        assertThat(GenieBookingCheckout.statusCode("FAILED")).isEqualTo("-2");
        assertThat(GenieBookingCheckout.statusCode("VOIDED")).isEqualTo("-3");
        assertThat(GenieBookingCheckout.statusCode("REFUNDED")).isNull();
        assertThat(GenieBookingCheckout.statusCode("REFUND_REQUESTED")).isNull();
        assertThat(GenieBookingCheckout.statusCode(null)).isNull();
    }

    @Test void webhookSignatureIsSha256OfNonceTimestampAndKey() {
        String good = GenieBookingCheckout.sha256Hex("n1" + "1700000000" + KEY);
        assertThat(genie(true).signatureValid("n1", "1700000000", good)).isTrue();
        assertThat(genie(true).signatureValid("n1", "1700000000", good.toUpperCase())).isTrue();
        assertThat(genie(true).signatureValid("n2", "1700000000", good)).isFalse();
        assertThat(genie(true).signatureValid(null, "1700000000", good)).isFalse();
    }

    @Test void fundingModesKeepLiveSandboxAndMockApart() {
        assertThat(FundingModes.sameEnvironment("PAYHERE", "GENIE")).isTrue();
        assertThat(FundingModes.sameEnvironment("PAYHERE_SANDBOX", "GENIE_SANDBOX")).isTrue();
        assertThat(FundingModes.sameEnvironment("GENIE", "GENIE_SANDBOX")).isFalse();
        assertThat(FundingModes.sameEnvironment("GENIE", "MOCK")).isFalse();
        assertThat(FundingModes.clearingAccount("GENIE")).isEqualTo("GENIE_CLEARING");
        assertThat(FundingModes.clearingAccount("GENIE_SANDBOX")).isEqualTo("GENIE_SANDBOX_CLEARING");
        assertThat(FundingModes.clearingAccount("PAYHERE")).isEqualTo("PAYHERE_CLEARING");
        assertThat(FundingModes.clearingAccount("MOCK")).isEqualTo("MOCK_CLEARING");
        assertThat(FundingModes.platformFeeAccount("GENIE_SANDBOX")).isEqualTo("SANDBOX_PLATFORM_FEE");
        assertThat(FundingModes.platformFeeAccount("GENIE")).isEqualTo("PLATFORM_FEE");
        assertThatIllegalArgumentException().isThrownBy(() -> FundingModes.clearingAccount("UNFUNDED"));
    }
}
