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

    @Test void savedCardCallsUseGenieCustomerApis() {
        var g = genie(true);
        server.expect(requestTo("https://api.uat.geniebiz.lk/public-customers/")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", KEY)).andExpect(jsonPath("$.name").value("Ann Silva"))
                .andExpect(jsonPath("$.email").value("ann@example.com")).andExpect(jsonPath("$.externalId").value("staging-U5"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("{\"id\":\"cust-1\",\"_id\":\"cust-1\"}"));
        server.expect(requestTo("https://api.uat.geniebiz.lk/public-customers/cust-1/tokens")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"items":[{"id":"tok-1","brand":"VISA","paddedCardNumber":"450875xxxxxx1019","tokenExpiryMonth":"01","tokenExpiryYear":"2039","token":"secret"},
                                  {"id":"tok-2","brand":"MASTERCARD","paddedCardNumber":"512345xxxxxx0008","deleted":true}],"count":2}""", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.uat.geniebiz.lk/public-customers/cust-1/tokens/tok-1")).andExpect(method(HttpMethod.DELETE))
                .andExpect(header("Authorization", KEY)).andRespond(withNoContent());
        assertThat(g.createCustomer("Ann Silva", "ann@example.com", "staging-U5")).isEqualTo("cust-1");
        var cards = g.cards("cust-1");
        assertThat(cards).hasSize(1); assertThat(cards.get(0).last4()).isEqualTo("1019"); assertThat(cards.get(0).brand()).isEqualTo("VISA");
        g.removeCard("cust-1", "tok-1");
        assertThatIllegalArgumentException().isThrownBy(() -> g.removeCard("cust-1", "../x"));
        server.verify();
    }

    @Test void addCardPageStoresCardWithoutBooking() {
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/v2/transactions"))
                .andExpect(jsonPath("$.addCardToVault").value(true)).andExpect(jsonPath("$.customerId").value("cust-1"))
                .andExpect(jsonPath("$.amount").value(1000)).andExpect(jsonPath("$.localId").value("CARD-1"))
                .andExpect(jsonPath("$.tokenizationDetails.tokenize").value(true))
                .andExpect(jsonPath("$.tokenizationDetails.paymentType").value("UNSCHEDULED"))
                .andExpect(jsonPath("$.tokenizationDetails.customerInitiated").doesNotExist())
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"id":"tx-9","amount":1000,"currency":"LKR","localId":"CARD-1","url":"https://transaction.uat.geniebiz.lk/tx-9"}"""));
        var c = genie(true).addCard("cust-1", "CARD-1");
        assertThat(c.launchMode()).isEqualTo(Checkout.REDIRECT); assertThat(c.actionUrl()).endsWith("tx-9");
        server.verify();
    }

    @Test void saveCardCheckoutAndSavedCardChargeSendCustomer() {
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/v2/transactions"))
                .andExpect(jsonPath("$.customerId").value("cust-1")).andExpect(jsonPath("$.tokenizationDetails.tokenize").value(true))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"id":"tx-1","amount":125050,"currency":"LKR","localId":"BR-order-1","url":"https://t/tx-1"}"""));
        genie(true).checkout(request, job, "cust-1", true);
        server.verify(); server.reset();
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/v2/transactions"))
                .andExpect(jsonPath("$.customerId").value("cust-1")).andExpect(jsonPath("$.tokenizationDetails").doesNotExist())
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"id":"tx-2","amount":125050,"currency":"LKR","localId":"BR-order-1","url":"https://t/tx-2"}"""));
        server.expect(requestTo("https://api.uat.geniebiz.lk/public-customers/charge")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.customerId").value("cust-1")).andExpect(jsonPath("$.transactionId").value("tx-2"))
                .andExpect(jsonPath("$.tokenId").value("tok-1")).andExpect(jsonPath("$.payerIpAddress").value("203.0.113.7"))
                .andRespond(withSuccess("""
                        {"id":"tx-2","state":"CONFIRMED","amount":125050,"currency":"LKR","localId":"BR-order-1"}""", MediaType.APPLICATION_JSON));
        var charge = genie(true).chargeSavedCard(request, job, "cust-1", "tok-1", "203.0.113.7");
        assertThat(charge.transactionId()).isEqualTo("tx-2"); assertThat(charge.charged().state()).isEqualTo("CONFIRMED");
        server.verify(); server.reset();
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/v2/transactions")).andRespond(withStatus(HttpStatus.CREATED)
                .contentType(MediaType.APPLICATION_JSON).body("""
                        {"id":"tx-3","amount":125050,"currency":"LKR","localId":"BR-order-1","url":"https://t/tx-3"}"""));
        server.expect(requestTo("https://api.uat.geniebiz.lk/public-customers/charge")).andRespond(withServerError());
        var failed = genie(true).chargeSavedCard(request, job, "cust-1", "tok-1", null);
        assertThat(failed.transactionId()).isEqualTo("tx-3"); assertThat(failed.charged()).isNull();
    }

    @Test void returnLinksGiveEachTransactionItsOwnRedirectButKeepCheckoutReturnUrl() {
        var g = genie(true);
        var links = new PaymentReturnLinks(true, "", "booking-key", "https://links.example.test", "", java.time.Clock.systemUTC());
        g.setReturnLinks(links);
        request.setUserId(5L);
        String[] sent = new String[1];
        server.expect(requestTo("https://api.uat.geniebiz.lk/public/v2/transactions"))
                .andExpect(r -> {
                    String body = ((org.springframework.mock.http.client.MockClientHttpRequest) r).getBodyAsString();
                    String value = com.jayway.jsonpath.JsonPath.read(body, "$.redirectUrl");
                    sent[0] = value;
                })
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
                        {"id":"tx-1","amount":125050,"currency":"LKR","localId":"BR-order-1","url":"https://t/tx-1"}"""));
        Checkout c = g.checkout(request, job);
        server.verify();
        assertThat(sent[0]).startsWith("https://api.example.test/api/v1/payments/genie/return?r=");
        var t = links.read(sent[0].substring(sent[0].indexOf("?r=") + 3)).orElseThrow();
        assertThat(t.flow()).isEqualTo(PaymentReturnLinks.Flow.BOOKING); assertThat(t.refId()).isEqualTo(7L); assertThat(t.userId()).isEqualTo(5L);
        assertThat(c.returnUrl()).isEqualTo("https://api.example.test/api/v1/payments/genie/return");
    }
}
