package com.jobhub.service.customer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.customer.CustomerDiscoveryApi.*;
import com.jobhub.dto.job.*;
import com.jobhub.dto.job.BookingRequestsApi.*;
import com.jobhub.entity.auth.User;
import com.jobhub.entity.job.*;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.*;
import com.jobhub.payments.PayHereBookingCheckout;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.job.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@ExtendWith(MockitoExtension.class)
class BookingRequestServiceTest {
    @Mock BookingRequestRepository requests;
    @Mock BookingOfferRepository offers;
    @Mock BookingRequestPolicyRepository policies;
    @Mock BookingDispatchEventRepository events;
    @Mock BookingPaymentNoticeRepository notices;
    @Mock ServiceOptionRepository options;
    @Mock ServiceProviderRepository providers;
    @Mock MarketRepository markets;
    @Mock UserRepository users;
    @Mock JobRepository jobs;
    @Mock CustomerDiscoveryService discovery;
    @Mock CustomerBookingService bookings;
    @Mock PayHereBookingCheckout checkout;
    @Mock com.jobhub.service.audit.AuditService audit;
    @Mock com.jobhub.service.finance.WalletService wallets;
    @Mock com.jobhub.payments.PaymentGateway paymentGateway;
    @Mock com.jobhub.repository.finance.PaymentInstrumentRepository instruments;
    @Mock LiveTrackingService tracking;
    @Mock ServiceCustomFieldRepository customFields;
    @Mock ProviderRotation rotation;
    @Spy BookingCodeCipher codes=new BookingCodeCipher(Base64.getEncoder().encodeToString(new byte[32]));
    @Spy ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    @InjectMocks BookingRequestService service;
    BookingRequest request;
    ServiceOption option;
    BookingRequestPolicy policy;
    Job job;
    Create input;
    List<BookingOffer> stored=new ArrayList<>();
    LocalDateTime start=LocalDateTime.now(ZoneOffset.UTC).plusDays(2).withNano(0);
    @BeforeEach void setup() {
        lenient().when(requests.lockByJobId(70L)).thenAnswer(i -> Optional.of(request));
        option=new ServiceOption();option.setOptionId(12L);option.setServiceProviderTypeId(3L);option.setStatus("ACTIVE");
        option.getServiceTypes().add(new ServiceTypeOption(3L,0,"ACTIVE"));option.setProviderSelectionMode("OPEN_REQUEST");
        policy=new BookingRequestPolicy();policy.setOptionId(12L);policy.setEnabled(true);
        var market=new Market();market.setMarketId(1L);market.setTimezone("UTC");
        var provider=new ServiceProvider();provider.setServiceProviderId(15L);provider.setUserId(9L);
        var booking=new CreateBookingRequest(3L,12L,null,null,"ONLINE",start,start.plusHours(1),null,null,null,null,null,null,List.of(),"CARD",null);
        input=new Create(1L,booking,null,null,null,null,null);
        job=new Job();job.setPaymentMethod("CARD");job.setJobId(70L);job.setMarketId(1L);job.setAssignedServiceProviderId(15L);job.setExpectedAmount(new BigDecimal("1000.00"));
        job.setCurrencyCode("LKR");job.setStartDatetime(start);job.setExpectedEndDatetime(start.plusHours(1));job.setJobStatus("AWAITING_PAYMENT");job.setPaymentStatus("PENDING");
        var customerUser=new User();customerUser.setStatus("ACTIVE");
        lenient().when(users.lockById(5L)).thenReturn(Optional.of(customerUser));
        lenient().when(options.findByOptionIdAndServiceProviderTypeId(12L,3L)).thenReturn(Optional.of(option));
        lenient().when(policies.findById(12L)).thenReturn(Optional.of(policy));
        lenient().when(markets.findById(1L)).thenReturn(Optional.of(market));
        lenient().when(providers.findById(15L)).thenReturn(Optional.of(provider));
        lenient().when(providers.findByUserId(9L)).thenReturn(Optional.of(provider));
        var candidate=new Candidate(15L,20L,12L,null,"Provider",null,null,null,null,null,null,1,List.of(),Map.of(),null);
        var results=new Results(Instant.now(),1L,"UTC",null,null,"OPEN_REQUEST",1,"AVAILABLE",1,0,100,false,List.of(candidate));
        lenient().when(discovery.search(eq(5L),any())).thenReturn(results);
        lenient().when(discovery.searchForProvider(eq(5L),any(),eq(15L))).thenReturn(results);
        lenient().when(bookings.quote(eq(5L),any())).thenReturn(new BookingQuoteResponse(1L,"LKR",job.getExpectedAmount(),start,start.plusHours(1),null,null,null));
        lenient().when(bookings.reserveRequestBooking(eq(5L),any())).thenReturn(job);
        lenient().when(requests.saveAndFlush(any())).thenAnswer(i -> {request=i.getArgument(0);request.setRequestId(1L);return request;});
        lenient().when(requests.lockById(1L)).thenAnswer(i -> Optional.ofNullable(request));
        lenient().when(requests.findByJobId(70L)).thenAnswer(i -> Optional.ofNullable(request));
        lenient().when(requests.findByPaymentOrderId(anyString())).thenAnswer(i -> Optional.ofNullable(request));
        lenient().when(requests.findIdByPaymentOrderId(anyString())).thenAnswer(i -> request==null?Optional.empty():Optional.of(request.getRequestId()));
        lenient().when(jobs.lockPaymentJob(70L)).thenReturn(Optional.of(job));
        lenient().when(jobs.findById(70L)).thenReturn(Optional.of(job));
        lenient().when(checkout.fundingMode()).thenReturn("PAYHERE_SANDBOX");
        lenient().when(wallets.settleCardBooking(5L,70L)).thenAnswer(i -> {
            job.setPaymentStatus("SETTLED");request.setSettlementStatus("POSTED");request.setSettlementOperationId(66L);
            return new com.jobhub.dto.customer.WalletApi.Operation(66L,"CARD_BOOKING_SETTLE",70L,"LKR",job.getExpectedAmount(),"POSTED");
        });
        // Like Hibernate's @CreationTimestamp, the server-local creation time is set on insert.
        lenient().when(offers.saveAndFlush(any())).thenAnswer(i -> {BookingOffer o=i.getArgument(0);o.setOfferId((long)stored.size()+1);
            if(o.getCreatedAt()==null)o.setCreatedAt(LocalDateTime.now());stored.add(o);return o;});
        lenient().when(offers.findAllByRequestIdOrderByOfferIdAsc(1L)).thenAnswer(i -> stored);
        lenient().when(offers.findAllByProviderIdAndStatusOrderByOfferIdAsc(anyLong(),eq("PENDING")))
                .thenAnswer(i -> stored.stream().filter(o -> o.getProviderId().equals(i.getArgument(0)) && "PENDING".equals(o.getStatus())).toList());
        lenient().when(offers.findById(anyLong())).thenAnswer(i -> stored.stream().filter(o -> o.getOfferId().equals(i.getArgument(0))).findFirst());
    }
    @Test void mockCardConfirmsAfterAcceptanceAndReplayDoesNotPayOrNotifyTwice() {
        when(paymentGateway.isMock()).thenReturn(true);
        accepted();
        var card=new com.jobhub.entity.finance.PaymentInstrument();card.setUserId(5L);card.setProvider("MOCK");
        card.setType("CARD");card.setStatus("VERIFIED_MOCK");card.setBrand("VISA");
        when(instruments.findById(7L)).thenReturn(Optional.of(card));
        var result=service.confirmMockCard(5L,1L,7L);
        assertThat(result.status()).isEqualTo("CONFIRMED");assertThat(result.paymentStatus()).isEqualTo("PAID");
        assertThat(result.paymentFundingMode()).isEqualTo("MOCK");
        assertThat(job.getPaymentStatus()).isEqualTo("PAID");
        service.confirmMockCard(5L,1L,7L);
        verify(notices,times(1)).saveAndFlush(any());
        verify(instruments,times(1)).findById(7L);
        verify(checkout,never()).requireReady();verify(checkout,never()).checkout(any(),any(),any());
        verifyNoInteractions(wallets);
        assertThatThrownBy(() -> service.confirmMockCard(5L,1L,8L)).isInstanceOf(ConflictException.class);
    }
    @Test void mockCardRejectsLiveModeWrongOwnerAndExpiredConfirmation() {
        assertThatThrownBy(() -> service.confirmMockCard(5L,1L,7L)).isInstanceOf(PaymentUnavailableException.class);
        when(paymentGateway.isMock()).thenReturn(true);accepted();
        assertThatThrownBy(() -> service.confirmMockCard(6L,1L,7L)).isInstanceOf(ResourceNotFoundException.class);
        var other=new com.jobhub.entity.finance.PaymentInstrument();other.setUserId(6L);
        when(instruments.findById(7L)).thenReturn(Optional.of(other));
        assertThatThrownBy(() -> service.confirmMockCard(5L,1L,7L)).isInstanceOf(ResourceNotFoundException.class);
        request.setConfirmationExpiresAt(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> service.confirmMockCard(5L,1L,7L)).isInstanceOf(ConflictException.class);
        verify(notices,never()).saveAndFlush(any());assertThat(job.getPaymentStatus()).isEqualTo("PENDING");
    }
    @Test void mockCardRequiresAcceptanceAndHostedConfirmExplainsMockRoute() {
        when(paymentGateway.isMock()).thenReturn(true);create();
        assertThatThrownBy(() -> service.confirmMockCard(5L,1L,7L)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.confirm(5L,1L,contact())).hasMessageContaining("confirm-mock-card");
    }
    void candidates(int count) {
        var candidates=new ArrayList<Candidate>();
        for(int i=0;i<count;i++) {
            long pid=15L+i,uid=9L+i;
            var provider=new ServiceProvider();provider.setServiceProviderId(pid);provider.setUserId(uid);
            lenient().when(providers.findById(pid)).thenReturn(Optional.of(provider));
            lenient().when(providers.findByUserId(uid)).thenReturn(Optional.of(provider));
            candidates.add(new Candidate(pid,20L+i,12L,null,"Provider "+pid,null,null,null,null,null,null,1,List.of(),Map.of(),null));
        }
        when(discovery.search(eq(5L),any())).thenReturn(new Results(Instant.now(),1L,"UTC",null,null,"OPEN_REQUEST",1,"AVAILABLE",count,0,100,false,candidates));
    }
    @Test void broadcastsTwentyWithOneDeadlineAndMovesToNextGroupAfterAllDecline() {
        candidates(23);create();assertThat(stored).hasSize(20);
        assertThat(stored).extracting(BookingOffer::getExpiresAt).containsOnly(stored.get(0).getExpiresAt());
        service.decline(9L,1L);assertThat(stored).hasSize(20);
        for(int i=1;i<20;i++)service.decline(9L+i,1L+i);
        assertThat(stored).hasSize(23);assertThat(request.getStatus()).isEqualTo("MATCHING");
        assertThat(stored.subList(20,23)).extracting(BookingOffer::getStatus).containsOnly("PENDING");
    }
    @Test void groupExpiryExpiresEveryOfferAndCustomerCancellationRevokesNextGroup() {
        candidates(23);create();stored.forEach(o -> o.setExpiresAt(Instant.now().minusSeconds(1)));
        service.expire(1L);assertThat(stored).hasSize(23);
        assertThat(stored.subList(0,20)).extracting(BookingOffer::getStatus).containsOnly("EXPIRED");
        service.cancel(5L,1L);
        assertThat(stored.subList(20,23)).extracting(BookingOffer::getStatus).containsOnly("CANCELLED");
        verify(events,times(20)).save(argThat(e -> "OFFER_EXPIRED".equals(e.getEventType())));
        verify(events,times(3)).save(argThat(e -> "OFFER_CANCELLED".equals(e.getEventType())));
    }
    @Test void firstAcceptanceRevokesOtherOffersAndUsesWinningProvidersOwnPrice() {
        candidates(3);
        when(bookings.quote(eq(5L),any())).thenAnswer(i -> {
            CreateBookingRequest b=i.getArgument(1);
            return new BookingQuoteResponse(1L,"LKR",new BigDecimal(b.providerId()==16L?"2000":"1000"),start,start.plusHours(1),null,null,null);
        });
        create();assertThat(service.providerOffers(10L).get(0).expectedAmount()).isEqualByComparingTo("2000");
        job.setExpectedAmount(new BigDecimal("2000"));job.setAssignedServiceProviderId(16L);
        service.accept(10L,2L);
        assertThat(request.getQuotedAmount()).isEqualByComparingTo("2000");
        assertThat(stored).extracting(BookingOffer::getStatus).containsExactly("CANCELLED","ACCEPTED","CANCELLED");
        assertThatThrownBy(() -> service.accept(9L,1L)).hasMessage("Already accepted by another provider");
        service.accept(10L,2L);verify(bookings,times(1)).reserveRequestBooking(any(),any());
        verify(events,times(2)).save(argThat(e -> "OFFER_CANCELLED".equals(e.getEventType())));
    }
    @Test void customGroupSizeAndUnavailableCandidatesDoNotWasteGroupSlots() {
        policy.setOfferGroupSize(2);candidates(4);
        when(bookings.quote(eq(5L),argThat(b -> b!=null && Long.valueOf(15L).equals(b.providerId()))))
            .thenThrow(new ConflictException("Unavailable"));
        create();assertThat(stored).extracting(BookingOffer::getProviderId).containsExactly(16L,17L);
    }
    @Test void providersOnPenaltyHoldOrSuspendedAreSkippedAndCannotAccept() {
        policy.setOfferGroupSize(2);candidates(4);
        providers.findById(15L).orElseThrow().setStatus(PenaltyHold.STATUS);
        providers.findById(16L).orElseThrow().setStatus("SUSPENDED");
        create();assertThat(stored).extracting(BookingOffer::getProviderId).containsExactly(17L,18L);
        providers.findById(17L).orElseThrow().setStatus(PenaltyHold.STATUS);
        assertThatThrownBy(() -> service.accept(11L,1L)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("unpaid penalties");
    }
    @Test void olderPolicyWritesPreserveGroupSizeAndNewWritesConfigureIt() {
        when(options.findLockedById(12L)).thenReturn(Optional.of(option));policy.setOfferGroupSize(7);
        var old=new Policy(false,120,30,120,600,new BigDecimal("50"));
        assertThat(service.setPolicy(12L,old).offerGroupSize()).isEqualTo(7);
        var updated=new Policy(false,120,30,120,600,new BigDecimal("50"),20);
        assertThat(service.setPolicy(12L,updated).offerGroupSize()).isEqualTo(20);
    }
    @Test void offersCarryHospitalNameAndFilterByMarketLocalStartDate() {
        var mapper=new ObjectMapper();
        var withHospital=new CreateBookingRequest(3L,12L,null,null,"ONLINE",start,start.plusHours(1),null,null,null,null,null,null,
                List.of(new CreateBookingRequest.Answer(41L,mapper.getNodeFactory().textNode("  Colombo General Hospital ")),
                        new CreateBookingRequest.Answer(42L,mapper.getNodeFactory().textNode("Ward 7"))),"CARD",null);
        input=new Create(1L,withHospital,null,null,null,null,null);
        candidates(1);create();
        var hospital=new ServiceCustomField();hospital.setFieldId(41L);hospital.setCode("CG_HOSPITAL_NAME");
        var ward=new ServiceCustomField();ward.setFieldId(42L);ward.setCode("CG_WARD");
        when(customFields.findAllByFieldIdIn(Set.of(41L,42L))).thenReturn(List.of(hospital,ward));

        var all=service.providerOffers(9L,null);
        assertThat(all).singleElement().extracting(Offer::hospitalName).isEqualTo("Colombo General Hospital");
        assertThat(service.providerOffers(9L,start.toLocalDate().toString())).hasSize(1);
        assertThat(service.providerOffers(9L,start.toLocalDate().plusDays(1).toString())).isEmpty();
        assertThatThrownBy(() -> service.providerOffers(9L,"2026-02-30")).isInstanceOf(InvalidInputException.class)
                .hasMessageContaining("YYYY-MM-DD");
        verify(customFields,times(2)).findAllByFieldIdIn(any());
    }
    @Test void offersWithoutHospitalAnswerReturnNullAndSkipFieldLookup() {
        candidates(1);create();
        assertThat(service.providerOffers(9L,null)).singleElement().extracting(Offer::hospitalName).isNull();
        verifyNoInteractions(customFields);
    }
    void create(){service.create(5L,"key",input);}
    @Test void providersTravellingToTheCustomerAreRungInRotationOrderNotByDistance() {
        candidates(4); // search order (nearest first): 15, 16, 17, 18
        var booking=new CreateBookingRequest(3L,12L,null,null,"PROVIDER_TO_CUSTOMER",start,start.plusHours(1),null,null,null,null,null,null,List.of(),"CARD",null);
        input=new Create(1L,booking,new Point(new BigDecimal("6.9"),new BigDecimal("79.9")),null,null,null,null);
        when(rotation.order(eq(12L),eq(List.of(15L,16L,17L,18L)),any())).thenReturn(List.of(18L,15L,17L,16L));
        create();
        assertThat(stored).extracting(BookingOffer::getProviderId).containsExactly(18L,15L,17L,16L);
    }
    @Test void onlineAndRouteRequestsKeepSearchOrder() {
        candidates(3);create();
        assertThat(stored).extracting(BookingOffer::getProviderId).containsExactly(15L,16L,17L);
        verifyNoInteractions(rotation);
    }
    @Test void searchLongerRediscoversPrioritizesNewProvidersAndExcludesDeclines() {
        candidates(3);create();var old=request;old.setStatus("UNMATCHED");
        stored.get(0).setStatus("DECLINED");
        stored.get(1).setStatus("EXPIRED");stored.get(1).setExpiresAt(Instant.now().minusSeconds(180));
        stored.get(2).setStatus("EXPIRED");stored.get(2).setExpiresAt(Instant.now().minusSeconds(10));
        candidates(4);
        doAnswer(i -> {request=i.getArgument(0);request.setRequestId(2L);return request;}).when(requests).saveAndFlush(any());
        when(offers.findAllByRequestIdOrderByOfferIdAsc(1L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(1L)).toList());
        when(offers.findAllByRequestIdOrderByOfferIdAsc(2L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(2L)).toList());
        var result=service.retry(5L,1L,"retry-key");
        assertThat(result.requestId()).isEqualTo(2L);assertThat(old.getStatus()).isEqualTo("UNMATCHED");
        assertThat(request.getRetryOfRequestId()).isEqualTo(1L);
        assertThat(stored.stream().filter(o -> o.getRequestId().equals(2L))).extracting(BookingOffer::getProviderId).containsExactly(18L,16L);
        verify(discovery,times(2)).search(eq(5L),any());verify(bookings,never()).reserveRequestBooking(any(),any());
    }
    @Test void searchLongerIsIdempotentAndCannotRestartMatchingOrPaidRequests() {
        create();assertThatThrownBy(() -> service.retry(5L,1L,"retry-key")).isInstanceOf(ConflictException.class);
        var old=request;old.setStatus("UNMATCHED");stored.get(0).setStatus("DECLINED");
        when(requests.lockById(1L)).thenReturn(Optional.of(old));
        doAnswer(i -> {request=i.getArgument(0);request.setRequestId(2L);return request;}).when(requests).saveAndFlush(any());
        when(offers.findAllByRequestIdOrderByOfferIdAsc(1L)).thenReturn(List.of(stored.get(0)));
        var result=service.retry(5L,1L,"retry-key");var retry=request;
        when(requests.findByUserIdAndIdempotencyKey(5L,"retry-key")).thenReturn(Optional.of(retry));
        assertThat(service.retry(5L,1L,"retry-key").requestId()).isEqualTo(result.requestId());
        verify(requests,times(2)).saveAndFlush(any());
        old.setJobId(70L);assertThatThrownBy(() -> service.retry(5L,1L,"other-key")).isInstanceOf(ConflictException.class);
    }
    @Test void retryWithExtraRaisesTheOfferForTheProviderOnlyAndTheAcceptedBooking() {
        create();var old=request;old.setStatus("UNMATCHED");stored.get(0).setStatus("DECLINED");
        when(requests.lockById(1L)).thenReturn(Optional.of(old));
        when(bookings.estimate(any())).thenReturn(new BookingQuoteResponse(1L,"LKR",new BigDecimal("1000.00"),null,null,null,null,null));
        var options=service.extraPayOptions(5L,1L);
        assertThat(options.choices()).extracting(c -> c.extraAmount().toPlainString()).containsExactly("50.00","100.00","200.00");
        when(bookings.quote(eq(5L),any())).thenReturn(new BookingQuoteResponse(1L,"LKR",new BigDecimal("1000.00"),start,start.plusHours(1),
                null,null,null,new BigDecimal("10.00"),new BigDecimal("100.00"),new BigDecimal("900.00")));
        candidates(2);
        doAnswer(i -> {request=i.getArgument(0);request.setRequestId(2L);return request;}).when(requests).saveAndFlush(any());
        when(offers.findAllByRequestIdOrderByOfferIdAsc(1L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(1L)).toList());
        when(offers.findAllByRequestIdOrderByOfferIdAsc(2L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(2L)).toList());
        when(requests.lockById(2L)).thenAnswer(i -> Optional.of(request));

        var view=service.retry(5L,1L,"retry-key",new BigDecimal("100.00"));
        assertThat(view.extraAmount()).isEqualByComparingTo("100");
        var offer=stored.stream().filter(o -> o.getRequestId().equals(2L)).findFirst().orElseThrow();
        assertThat(offer.getQuotedAmount()).isEqualByComparingTo("1100");
        assertThat(offer.getPlatformFee()).isEqualByComparingTo("100");
        assertThat(offer.getProviderEarnings()).isEqualByComparingTo("1000");

        job.setExpectedAmount(new BigDecimal("1000.00"));job.setTotalAmount(new BigDecimal("1000.00"));
        job.setPlatformFeePercentage(new BigDecimal("10.00"));job.setPlatformFee(new BigDecimal("100.00"));
        job.setProviderEarnings(new BigDecimal("900.00"));job.setAssignedServiceProviderId(offer.getProviderId());
        service.accept(providers.findById(offer.getProviderId()).orElseThrow().getUserId(),offer.getOfferId());
        assertThat(job.getExpectedAmount()).isEqualByComparingTo("1100");
        assertThat(job.getTotalAmount()).isEqualByComparingTo("1100");
        assertThat(job.getProviderEarnings()).isEqualByComparingTo("1000");
        assertThat(job.getPlatformFee()).isEqualByComparingTo("100");
        assertThat(job.getExtraAmount()).isEqualByComparingTo("100");
        assertThat(request.getQuotedAmount()).isEqualByComparingTo("1100");
    }
    @Test void retryCannotLowerOrExceedTheExtra() {
        create();var old=request;old.setStatus("UNMATCHED");old.setExtraAmount(new BigDecimal("100.00"));stored.get(0).setStatus("DECLINED");
        when(requests.lockById(1L)).thenReturn(Optional.of(old));
        when(bookings.estimate(any())).thenReturn(new BookingQuoteResponse(1L,"LKR",new BigDecimal("1000.00"),null,null,null,null,null));
        assertThatThrownBy(() -> service.retry(5L,1L,"k1",new BigDecimal("50.00"))).hasMessageContaining("cannot be lower");
        assertThatThrownBy(() -> service.retry(5L,1L,"k2",new BigDecimal("500.01"))).hasMessageContaining("at most");
        verify(requests,times(1)).saveAndFlush(any());
    }
    /** A paid, confirmed booking (job 70, provider 15) whose request is kept as the parent of an extension. */
    BookingRequest confirmedParent() {
        create();var parent=request;
        parent.setStatus("CONFIRMED");parent.setJobId(70L);
        job.setJobStatus("CONFIRMED");job.setPaymentStatus("PAID");job.setSchedulingModel("TIME_BASED");
        job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(30).withNano(0));
        job.setExpectedEndDatetime(job.getStartDatetime().plusHours(3));
        stored.forEach(o -> o.setStatus("ACCEPTED"));
        lenient().when(requests.findByJobId(70L)).thenReturn(Optional.of(parent));
        lenient().when(requests.lockByJobId(70L)).thenReturn(Optional.of(parent));
        lenient().doAnswer(i -> {request=i.getArgument(0);request.setRequestId(2L);return request;}).when(requests).saveAndFlush(any());
        lenient().when(offers.findAllByRequestIdOrderByOfferIdAsc(1L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(1L)).toList());
        lenient().when(offers.findAllByRequestIdOrderByOfferIdAsc(2L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(2L)).toList());
        lenient().when(requests.lockById(2L)).thenAnswer(i -> Optional.of(request));
        return parent;
    }
    @Test void extensionStartsAtTheBookingEndRingsOnlyTheSameProviderForTwoMinutesWithoutNotice() {
        var parent=confirmedParent();
        policy.setMinimumNoticeMinutes(10000);policy.setOfferTimeoutSeconds(45);
        var view=service.extend(5L,70L,"ext-1",new Extend(2,null));
        assertThat(view.extendsJobId()).isEqualTo(70L);
        assertThat(request).isNotSameAs(parent);
        var booking=read(request);
        assertThat(booking.startDatetime()).isEqualTo(job.getExpectedEndDatetime());
        assertThat(booking.expectedEndDatetime()).isEqualTo(job.getExpectedEndDatetime().plusHours(2));
        assertThat(booking.paymentMethod()).isEqualTo("CARD");
        verify(discovery).searchForProvider(eq(5L),any(),eq(15L));
        var offer=stored.stream().filter(o -> o.getRequestId().equals(2L)).findFirst().orElseThrow();
        assertThat(offer.getProviderId()).isEqualTo(15L);
        assertThat(offer.getExpiresAt()).isAfter(Instant.now().plusSeconds(110)).isBefore(Instant.now().plusSeconds(121));
        assertThat(service.providerOffers(9L)).extracting(Offer::extendsJobId).containsExactly(70L);
        // replay with the same key returns the same request
        when(requests.findByUserIdAndIdempotencyKey(5L,"ext-1")).thenReturn(Optional.of(request));
        assertThat(service.extend(5L,70L,"ext-1",new Extend(2,null)).requestId()).isEqualTo(2L);
    }
    // ---- Offer timing contract (offeredAt / responseWindowSeconds / serverTime) ----
    private List<BookingDispatchEvent> offerEvents() {
        var captor=org.mockito.ArgumentCaptor.forClass(BookingDispatchEvent.class);
        verify(events,atLeast(0)).save(captor.capture());
        return captor.getAllValues().stream().filter(e -> "BOOKING_OFFER".equals(e.getEventType())).toList();
    }
    @Test void normalOfferReportsOfferedAtWindowAndServerTimeConsistentlyWithItsEvent() {
        policy.setOfferTimeoutSeconds(60);
        Instant before=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        create();
        var offer=service.providerOffers(9L).get(0);
        Instant after=Instant.now();
        assertThat(offer.offeredAt()).isBetween(before,after);
        assertThat(offer.offeredAt().getNano()%1_000_000).isZero();
        assertThat(offer.expiresAt()).isEqualTo(stored.get(0).getExpiresAt());
        assertThat(offer.responseWindowSeconds()).isEqualTo(60L);
        assertThat(offer.serverTime()).isAfterOrEqualTo(offer.offeredAt()).isBeforeOrEqualTo(Instant.now());
        assertThat(offer.serviceTypeId()).isEqualTo(3L);assertThat(offer.optionId()).isEqualTo(12L);
        var event=offerEvents().get(0);
        assertThat(event.getCreatedAt()).isEqualTo(offer.offeredAt());
        assertThat(event.getExpiresAt()).isEqualTo(offer.expiresAt());
    }
    @Test void offeredAtComesFromTheOfferRowAndIsStableAcrossReads() {
        doAnswer(i -> {BookingOffer o=i.getArgument(0);o.setOfferId((long)stored.size()+1);
            o.setCreatedAt(LocalDateTime.now().withNano(123_456_789));stored.add(o);return o;}).when(offers).saveAndFlush(any());
        create();
        var first=service.providerOffers(9L).get(0);var second=service.providerOffers(9L).get(0);
        assertThat(first.offeredAt()).isEqualTo(second.offeredAt());
        assertThat(first.offeredAt().getNano()%1_000_000_000).isEqualTo(123_000_000);
        assertThat(offerEvents().get(0).getCreatedAt()).isEqualTo(first.offeredAt());
    }
    @Test void deadlineCappedOfferReportsTheShortenedWindowAndDoesNotExtendExpiry() {
        policy.setOfferTimeoutSeconds(60);policy.setMatchingTimeoutSeconds(20);
        create();
        var offer=service.providerOffers(9L).get(0);
        assertThat(offer.expiresAt()).isEqualTo(request.getExpiresAt());
        assertThat(offer.responseWindowSeconds()).isBetween(19L,20L);
    }
    @Test void shortResponseWindowIsReportedExactly() {
        policy.setOfferTimeoutSeconds(5);create();
        assertThat(service.providerOffers(9L).get(0).responseWindowSeconds()).isEqualTo(5L);
    }
    @Test void simultaneousGroupOffersShareTheDeadlineAndEachReportItsOwnTiming() {
        candidates(3);create();
        var listed=java.util.stream.IntStream.range(0,3).mapToObj(i -> service.providerOffers(9L+i).get(0)).toList();
        assertThat(listed).extracting(Offer::expiresAt).containsOnly(stored.get(0).getExpiresAt());
        assertThat(listed).allSatisfy(o -> assertThat(o.responseWindowSeconds()).isBetween(59L,60L));
        assertThat(offerEvents()).hasSize(3).extracting(BookingDispatchEvent::getCreatedAt)
                .containsExactlyElementsOf(listed.stream().map(Offer::offeredAt).toList());
    }
    @Test void directOfferCarriesTheSameTimingFields() {
        option.setProviderSelectionMode("DIRECT_REQUEST");
        var booking=new CreateBookingRequest(3L,12L,15L,null,"ONLINE",start,start.plusHours(1),null,null,null,null,null,null,List.of(),"CARD",null);
        input=new Create(1L,booking,null,null,null,null,null);
        create();
        var offer=service.providerOffers(9L).get(0);
        assertThat(offer.offeredAt()).isNotNull();assertThat(offer.responseWindowSeconds()).isEqualTo(60L);
    }
    @Test void extensionOfferReportsItsLongerSameProviderWindow() {
        confirmedParent();policy.setMinimumNoticeMinutes(10000);policy.setOfferTimeoutSeconds(45);
        service.extend(5L,70L,"ext-t",new Extend(2,null));
        var offer=service.providerOffers(9L).stream().filter(o -> o.extendsJobId()!=null).findFirst().orElseThrow();
        assertThat(offer.responseWindowSeconds()).isEqualTo(120L);
        assertThat(offer.expiresAt()).isEqualTo(stored.get(stored.size()-1).getExpiresAt());
    }
    private CreateBookingRequest read(BookingRequest r) {
        try{return mapper.readValue(r.getPayloadJson(),Create.class).booking();}catch(Exception e){throw new IllegalStateException(e);}
    }
    @Test void extensionNeedsAPaidActiveUnfinishedBookingWithoutAnotherExtension() {
        var parent=confirmedParent();
        assertThatThrownBy(() -> service.extend(6L,70L,"k",new Extend(1,null))).isInstanceOf(ResourceNotFoundException.class);
        job.setPaymentStatus("PENDING");
        assertThatThrownBy(() -> service.extend(5L,70L,"k",new Extend(1,null))).hasMessageContaining("paid booking");
        job.setPaymentStatus("PAID");
        job.setExpectedEndDatetime(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        assertThatThrownBy(() -> service.extend(5L,70L,"k",new Extend(1,null))).hasMessageContaining("end time");
        job.setExpectedEndDatetime(LocalDateTime.now(ZoneOffset.UTC).plusHours(1));
        var arranging=new BookingRequest();arranging.setStatus("AWAITING_CUSTOMER_CONFIRMATION");
        when(requests.findAllByExtendsJobIdOrderByRequestIdAsc(70L)).thenReturn(List.of(arranging));
        assertThatThrownBy(() -> service.extend(5L,70L,"k",new Extend(1,null))).hasMessageContaining("already being arranged");
        arranging.setStatus("CONFIRMED");arranging.setJobId(71L);
        assertThatThrownBy(() -> service.extend(5L,70L,"k",new Extend(1,null))).hasMessageContaining("extend booking 71 instead");
        job.setSchedulingModel("ROUTE_BASED");
        assertThatThrownBy(() -> service.extend(5L,70L,"k",new Extend(1,null))).hasMessageContaining("time-booked");
        verify(requests,times(1)).saveAndFlush(any());
        assertThat(parent.getStatus()).isEqualTo("CONFIRMED");
    }
    @Test void anUnansweredExtensionCanSearchEveryProviderWithTheNormalRingTime() {
        confirmedParent();policy.setOfferTimeoutSeconds(45);
        service.extend(5L,70L,"ext-1",new Extend(2,null));
        var first=request;first.setStatus("UNMATCHED");
        stored.stream().filter(o -> o.getRequestId().equals(2L)).forEach(o -> o.setStatus("DECLINED"));
        when(requests.lockById(2L)).thenReturn(Optional.of(first));
        candidates(3);
        doAnswer(i -> {request=i.getArgument(0);request.setRequestId(3L);return request;}).when(requests).saveAndFlush(any());
        when(offers.findAllByRequestIdOrderByOfferIdAsc(3L)).thenAnswer(i -> stored.stream().filter(o -> o.getRequestId().equals(3L)).toList());
        service.retry(5L,2L,"ext-2");
        assertThat(request.getExtendsJobId()).isEqualTo(70L);
        var offers3=stored.stream().filter(o -> o.getRequestId().equals(3L)).toList();
        assertThat(offers3).extracting(BookingOffer::getProviderId).doesNotContain(15L).isNotEmpty();
        assertThat(offers3.get(0).getExpiresAt()).isBefore(Instant.now().plusSeconds(46));

        job.setJobStatus("CANCELLED");
        assertThatThrownBy(() -> service.retry(5L,2L,"ext-3")).hasMessageContaining("was cancelled");
    }
    @Test void startingASameProviderExtensionFinishesTheEarlierPartAndConfirmingItConfirmsBoth() {
        var parent=confirmedParent();parent.setStatus("IN_PROGRESS");job.setJobStatus("IN_PROGRESS");
        var ext=new BookingRequest();ext.setRequestId(2L);ext.setUserId(5L);ext.setJobId(71L);ext.setExtendsJobId(70L);ext.setStatus("CONFIRMED");
        var extJob=new Job();extJob.setJobId(71L);extJob.setMarketId(1L);extJob.setAssignedServiceProviderId(15L);
        extJob.setJobStatus("CONFIRMED");extJob.setPaymentMethod("CARD");extJob.setPaymentStatus("PAID");
        lenient().when(jobs.lockPaymentJob(71L)).thenReturn(Optional.of(extJob));lenient().when(requests.lockByJobId(71L)).thenReturn(Optional.of(ext));
        service.startExtension(ext,extJob);
        assertThat(ext.getStatus()).isEqualTo("IN_PROGRESS");assertThat(extJob.getActualStartDatetime()).isNotNull();
        assertThat(parent.getStatus()).isEqualTo("AWAITING_COMPLETION_CONFIRMATION");
        assertThat(job.getJobStatus()).isEqualTo("AWAITING_COMPLETION_CONFIRMATION");
        verify(events).save(argThat(e -> "EXTENSION_STARTED".equals(e.getEventType())));

        ext.setStatus("AWAITING_COMPLETION_CONFIRMATION");extJob.setJobStatus("AWAITING_COMPLETION_CONFIRMATION");
        service.confirmCompletion(5L,71L);
        assertThat(ext.getStatus()).isEqualTo("COMPLETED");
        assertThat(parent.getStatus()).isEqualTo("COMPLETED");
        verify(wallets).settleCardBooking(5L,71L);verify(wallets).settleCardBooking(5L,70L);
    }
    @Test void searchLongerChecksOwnerAndCurrentAdvanceNotice() {
        create();request.setStatus("UNMATCHED");stored.get(0).setStatus("EXPIRED");
        assertThatThrownBy(() -> service.retry(6L,1L,"retry-key")).isInstanceOf(ResourceNotFoundException.class);
        policy.setMinimumNoticeMinutes(10000);
        assertThatThrownBy(() -> service.retry(5L,1L,"retry-key")).hasMessage(BookingNoticeService.message(10000));
        verify(requests,times(1)).saveAndFlush(any());
    }
    void accepted(){create();service.accept(9L,1L);}
    Confirm contact(){return new Confirm("VISA","A","B","a@example.com","0771234567","Address","Colombo","Sri Lanka");}
    void paying(){accepted();when(checkout.checkout(any(),any(),any())).thenReturn(new Checkout("https://sandbox.payhere.lk/pay/checkout",Map.of(),"PAYMENT_PENDING"));service.confirm(5L,1L,contact());}
    Map<String,String> notification(String status,String paymentId){return Map.of("order_id",request.getPaymentOrderId(),"payhere_amount","1000.00","payhere_currency","LKR","status_code",status,"payment_id",paymentId,"method","VISA");}

    void walletInput() {
        var b=input.booking();input=new Create(1L,new CreateBookingRequest(b.serviceTypeId(),b.optionId(),b.providerId(),b.providerIds(),
            b.deliveryMode(),b.startDatetime(),b.expectedEndDatetime(),b.requestedPickupTime(),b.pickup(),b.destination(),b.providerLocationId(),
            b.meetingPoint(),b.customerNote(),b.answers(),"WALLET",b.pricingSelections()),null,null,null,null,null);
        job.setPaymentMethod("WALLET");
        lenient().when(bookings.estimate(any())).thenReturn(new BookingQuoteResponse(1L,"LKR",new BigDecimal("1000"),null,null,null,null,null));
        lenient().when(wallets.reserveRequestBooking(5L,70L)).thenAnswer(i -> {
            job.setPaymentStatus("RESERVED");return new com.jobhub.dto.customer.WalletApi.Operation(50L,"BOOKING_RESERVE",70L,"LKR",
                job.getExpectedAmount(),"POSTED",null,null,null,"PAYHERE",null);
        });
        lenient().when(wallets.settleRequestWalletBooking(5L,70L)).thenAnswer(i -> {
            job.setPaymentStatus("SETTLED");request.setPaymentStatus("SETTLED");request.setSettlementStatus("POSTED");
            return new com.jobhub.dto.customer.WalletApi.Operation(66L,"WALLET_BOOKING_SETTLE",70L,"LKR",job.getExpectedAmount(),"POSTED");
        });
    }
    @Test void walletFlowReservesOnlyAfterAcceptanceAndCreditsOnlyAtCompletion() {
        walletInput();accepted();verify(wallets,never()).reserveRequestBooking(any(),any());
        var first=service.confirmWallet(5L,1L);assertThat(first.status()).isEqualTo("CONFIRMED");
        assertThat(first.paymentStatus()).isEqualTo("RESERVED");assertThat(first.paymentMethod()).isEqualTo("WALLET");
        assertThat(first.paymentFundingMode()).isEqualTo("PAYHERE");
        assertThat(service.confirmWallet(5L,1L).status()).isEqualTo("CONFIRMED");verify(wallets,times(1)).reserveRequestBooking(5L,70L);
        verify(tracking,times(1)).onConfirmed(job);
        job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC));service.verifyStartCode(9L,70L,codes.decrypt(request.getStartCode()));
        service.requestCompletion(9L,70L);verify(wallets,never()).settleRequestWalletBooking(any(),any());
        service.confirmCompletion(5L,70L);service.confirmCompletion(5L,70L);
        assertThat(job.getPaymentStatus()).isEqualTo("SETTLED");assertThat(request.getPaymentStatus()).isEqualTo("SETTLED");
        verify(wallets,never()).settleCardBooking(any(),any());verifyNoInteractions(checkout);
    }
    @Test void walletInsufficiencyOpensOneThirtyMinuteRetryWindowThatIsNotReset() {
        walletInput();accepted();
        assertThat(request.getConfirmationExpiresAt()).isBefore(Instant.now().plusSeconds(121));
        doThrow(new InsufficientWalletFundsException("LKR",new BigDecimal("1000"),new BigDecimal("200"))).when(wallets).reserveRequestBooking(5L,70L);
        assertThatThrownBy(() -> service.confirmWallet(5L,1L)).isInstanceOf(InsufficientWalletFundsException.class);
        assertThat(request.getStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");assertThat(request.getPaymentStatus()).isEqualTo("FAILED");
        var retryDeadline=request.getConfirmationExpiresAt();
        assertThat(retryDeadline).isAfter(Instant.now().plusSeconds(1790)).isBefore(Instant.now().plusSeconds(1801));
        assertThat(request.getPaymentRetryStartedAt()).isNotNull();
        assertThat(request.getStartCode()).isNull();assertThat(job.getPaymentStatus()).isEqualTo("PENDING");
        assertThatThrownBy(() -> service.confirmWallet(5L,1L)).isInstanceOf(InsufficientWalletFundsException.class);
        assertThat(request.getConfirmationExpiresAt()).isEqualTo(retryDeadline);
        verify(events,times(2)).save(argThat(e -> "PAYMENT_FAILED".equals(e.getEventType())));
        var window=service.paymentWindow(5L,1L,false);
        assertThat(window.canPay()).isTrue();assertThat(window.paymentRetryStartedAt()).isEqualTo(request.getPaymentRetryStartedAt());
    }
    @Test void walletOnlyRequestDoesNotRequirePayHereAndCannotUseCardCheckout() {
        walletInput();option.setAllowedPaymentMethods(Set.of("WALLET"));
        lenient().doThrow(new PaymentUnavailableException("not configured")).when(checkout).requireReady();
        accepted();assertThatThrownBy(() -> service.confirm(5L,1L,contact())).isInstanceOf(ConflictException.class);
        verify(checkout,never()).requireReady();
        request.setConfirmationExpiresAt(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> service.confirmWallet(5L,1L)).isInstanceOf(ConflictException.class);
        verify(wallets,never()).reserveRequestBooking(any(),any());
    }
    @Test void lowWalletBalanceRejectsTheRequestBeforeAnyProviderIsContacted() {
        walletInput();
        doThrow(new InsufficientWalletFundsException("LKR",new BigDecimal("1000"),new BigDecimal("200")))
            .when(wallets).requireAvailable(5L,"LKR",new BigDecimal("1000"));
        var error=catchThrowableOfType(this::create,InsufficientWalletFundsException.class);
        assertThat(error.getShortfall()).isEqualByComparingTo("800");
        verify(requests,never()).saveAndFlush(any());verifyNoInteractions(offers,discovery);
        verify(wallets,never()).reserveRequestBooking(any(),any());
    }
    @Test void walletBalanceIsCheckedAgainstTheProviderlessEstimateWithoutReserving() {
        option.setProviderSelectionMode("DIRECT_REQUEST");walletInput();var b=input.booking();
        input=new Create(1L,new CreateBookingRequest(3L,12L,15L,null,"ONLINE",b.startDatetime(),b.expectedEndDatetime(),null,null,null,null,null,null,List.of(),"WALLET",null),null,null,null,null,null);
        create();
        var estimate=ArgumentCaptor.forClass(Estimate.class);verify(bookings).estimate(estimate.capture());
        assertThat(estimate.getValue().booking().providerId()).isNull();assertThat(estimate.getValue().marketId()).isEqualTo(1L);
        verify(wallets).requireAvailable(5L,"LKR",new BigDecimal("1000"));verify(wallets,never()).reserveRequestBooking(any(),any());
        assertThat(stored).hasSize(1);
    }
    @Test void cardRequestsSkipTheWalletBalanceCheck() {
        create();verify(wallets,never()).requireAvailable(any(),any(),any());verify(bookings,never()).estimate(any());
    }
    @Test void cardRequestCannotBeConfirmedWithWalletAndUnacceptedWalletCannotConfirm() {
        accepted();assertThatThrownBy(() -> service.confirmWallet(5L,1L)).isInstanceOf(ConflictException.class);
        walletInput();request.setPayloadJson(writeWalletInput());request.setJobId(null);
        assertThatThrownBy(() -> service.confirmWallet(5L,1L)).isInstanceOf(ConflictException.class);
    }
    String writeWalletInput(){try{return mapper.writeValueAsString(input);}catch(Exception e){throw new RuntimeException(e);}}
    @Test void openDispatchValidatesBeforeOfferingWithoutCreatingOrChargingJob(){
        var result=service.create(5L,"key",input);
        assertThat(result.status()).isEqualTo("MATCHING");assertThat(stored).hasSize(1);
        assertThat(result.expectedAmount()).isEqualByComparingTo("1000");
        verify(bookings).validateRequestFields(5L,input.booking());verify(bookings,never()).reserveRequestBooking(any(),any());
        verify(checkout,never()).checkout(any(),any(),any());
    }
    @Test void invalidRequiredFieldsNeverCreateRequestOrOffers(){
        doThrow(new IllegalArgumentException("Ward is required")).when(bookings).validateRequestFields(any(),any());
        assertThatIllegalArgumentException().isThrownBy(this::create);verify(requests,never()).saveAndFlush(any());verifyNoInteractions(offers);
    }
    @Test void directDispatchTargetsSelectedProviderBeforePagination(){
        option.setProviderSelectionMode("DIRECT_REQUEST");var b=input.booking();
        input=new Create(1L,new CreateBookingRequest(3L,12L,15L,null,"ONLINE",b.startDatetime(),b.expectedEndDatetime(),null,null,null,null,null,null,List.of(),"CARD",null),null,null,null,null,null);
        create();assertThat(request.getSelectionMode()).isEqualTo("DIRECT_REQUEST");verify(discovery).searchForProvider(eq(5L),any(),eq(15L));verify(discovery,never()).search(any(),any());
        service.decline(9L,1L);assertThat(request.getStatus()).isEqualTo("UNMATCHED");assertThat(stored).hasSize(1);
    }
    @Test void duplicateCreateReturnsExistingRequestAndChangedPayloadConflicts(){
        create();when(requests.findByUserIdAndIdempotencyKey(5L,"key")).thenReturn(Optional.of(request));
        assertThat(service.create(5L,"key",input).requestId()).isEqualTo(1L);
        var changed=new Create(1L,input.booking(),null,new BigDecimal("20"),null,null,null);
        assertThatThrownBy(() -> service.create(5L,"key",changed)).isInstanceOf(ConflictException.class);
        verify(requests,times(1)).saveAndFlush(any());
    }
    private void startAt(LocalDateTime at){
        input=new Create(1L,new CreateBookingRequest(3L,12L,null,null,"ONLINE",at,at.plusHours(1),null,null,null,null,null,null,List.of(),"CARD",null),null,null,null,null,null);
    }
    @Test void optionNoticeAppliesEvenWhenPolicyAllowsLess(){
        policy.setMinimumNoticeMinutes(0);
        startAt(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(60).withNano(0));
        assertThatIllegalArgumentException().isThrownBy(this::create).withMessage(BookingNoticeService.message(120));
        verify(requests,never()).saveAndFlush(any());
    }
    @Test void instantOptionAcceptsNowButNotThePast(){
        option.setMinimumNoticeMinutes(0);policy.setMinimumNoticeMinutes(0);
        startAt(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(30).withNano(0));
        assertThatIllegalArgumentException().isThrownBy(this::create).withMessage(BookingNoticeService.message(0));
        startAt(LocalDateTime.now(ZoneOffset.UTC).withNano(0));
        create();
        verify(requests).saveAndFlush(any());
    }
    @Test void minimumNoticeAndUnsupportedTeamPreventDispatch(){
        policy.setMinimumNoticeMinutes(10000);assertThatIllegalArgumentException().isThrownBy(this::create);
        policy.setMinimumNoticeMinutes(120);option.setFulfillmentModel("ONE_CUSTOMER_MANY_PROVIDERS");
        assertThatIllegalArgumentException().isThrownBy(this::create);verify(requests,never()).saveAndFlush(any());
    }
    @Test void nowRequestStartsAtAcceptanceKeepingDuration(){
        var requested=LocalDateTime.now(ZoneOffset.UTC).minusMinutes(3).withNano(0);
        job.setStartDatetime(requested);job.setExpectedEndDatetime(requested.plusMinutes(40));
        service.startNoEarlierThanAcceptance(job);
        assertThat(job.getStartDatetime()).isAfter(requested.plusMinutes(2));
        assertThat(Duration.between(job.getStartDatetime(),job.getExpectedEndDatetime())).isEqualTo(Duration.ofMinutes(40));
        var later=LocalDateTime.now(ZoneOffset.UTC).plusHours(3).withNano(0);
        job.setStartDatetime(later);job.setExpectedEndDatetime(later.plusMinutes(40));
        service.startNoEarlierThanAcceptance(job);
        assertThat(job.getStartDatetime()).isEqualTo(later);
    }
    @Test void acceptingReservesCapacityAndWaitsForCustomerWithoutPayment(){
        accepted();assertThat(request.getStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");assertThat(request.getJobId()).isEqualTo(70L);
        assertThat(stored.get(0).getStatus()).isEqualTo("ACCEPTED");assertThat(request.getConfirmationExpiresAt()).isAfter(Instant.now());
        service.accept(9L,1L);verify(bookings,times(1)).reserveRequestBooking(any(),any());verify(checkout,never()).checkout(any(),any(),any());
    }
    @Test void expiredOfferCannotReserveAndWorkerExpiresIt(){
        create();stored.get(0).setExpiresAt(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> service.accept(9L,1L)).isInstanceOf(ConflictException.class);
        service.expire(1L);assertThat(request.getStatus()).isEqualTo("UNMATCHED");verify(bookings,never()).reserveRequestBooking(any(),any());
    }
    @Test void expiredConfirmationReleasesPendingJob(){
        accepted();request.setConfirmationExpiresAt(Instant.now().minusSeconds(1));service.expire(1L);
        assertThat(request.getStatus()).isEqualTo("EXPIRED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> service.confirm(5L,1L,contact())).isInstanceOf(ConflictException.class);
    }
    @Test void customerOwnershipAndOfferOwnershipAreEnforced(){
        create();assertThatThrownBy(() -> service.get(99L,1L)).isInstanceOf(ResourceNotFoundException.class);
        var stranger=new ServiceProvider();stranger.setServiceProviderId(22L);when(providers.findByUserId(99L)).thenReturn(Optional.of(stranger));
        assertThatThrownBy(() -> service.accept(99L,1L)).isInstanceOf(ResourceNotFoundException.class);
    }
    @Test void confirmReturnsHostedCheckoutOnceAndNeverConfirmsFromClient(){
        paying();service.confirm(5L,1L,contact());
        verify(checkout,times(1)).checkout(any(),any(),any());assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        assertThat(job.getJobStatus()).isEqualTo("AWAITING_PAYMENT");assertThat(request.getStartCode()).isNull();
    }
    @Test void customerCancelsPendingPaymentAndLateSuccessGoesToRefundReview(){
        paying();
        var window=service.paymentWindow(5L,1L,false);
        assertThat(window.canCancel()).isTrue();
        assertThat(window.paymentReviewAt()).isEqualTo(request.getPaymentStartedAt().plus(java.time.Duration.ofMinutes(15)));
        service.cancel(5L,1L);
        assertThat(service.get(5L,1L).paymentReviewAt()).isNull();
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(request.getPaymentStatus()).isEqualTo("CANCELLED");
        assertThat(request.getOutcomeReason()).isEqualTo("CUSTOMER_CANCELLED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        service.notification(notification("2","pay-1"));
        assertThat(request.getStatus()).isEqualTo("PAYMENT_REVIEW");assertThat(request.getPaymentStatus()).isEqualTo("REFUND_REVIEW");
    }
    @Test void verifiedSuccessConfirmsAndStoresProtectedStartCode(){
        paying();service.notification(notification("2","pay-1"));
        assertThat(request.getStatus()).isEqualTo("CONFIRMED");assertThat(job.getPaymentStatus()).isEqualTo("PAID");
        assertThat(codes.decrypt(request.getStartCode())).matches("[0-9]{4}");
        verify(checkout).verify(any());verify(notices).saveAndFlush(any());
    }
    @Test void replayedNotificationDoesNotRegenerateCodesOrTransitionAgain(){
        paying();service.notification(notification("2","pay-1"));String protectedCode=request.getStartCode();
        var previous=new BookingPaymentNotice();previous.setRequestId(1L);
        when(notices.lockByPaymentIdAndStatusCode("pay-1","2")).thenReturn(Optional.of(previous));
        service.notification(notification("2","pay-1"));assertThat(request.getStartCode()).isEqualTo(protectedCode);
        verify(notices,times(1)).saveAndFlush(any());
    }
    @Test void wrongAmountCannotConfirmAndFailureCannotUndoPaidBooking(){
        paying();var bad=new HashMap<>(notification("2","pay-1"));bad.put("payhere_amount","1.00");
        assertThatIllegalArgumentException().isThrownBy(() -> service.notification(bad));assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        service.notification(notification("2","pay-1"));service.notification(notification("-2","pay-1"));
        assertThat(request.getStatus()).isEqualTo("CONFIRMED");assertThat(job.getPaymentStatus()).isEqualTo("PAID");
    }
    @Test void unknownPaymentAutoCancelsAfterFifteenMinutesAndLateSuccessGoesToRefundReview(){
        paying();request.setPaymentStartedAt(Instant.now().minusSeconds(1000));service.expire(1L);
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(request.getOutcomeReason()).isEqualTo("PAYMENT_TIMEOUT");
        assertThat(request.getPaymentStatus()).isEqualTo("CANCELLED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        verify(events).save(argThat(e -> "BOOKING_AUTO_CANCELLED".equals(e.getEventType())));
        verify(events).save(argThat(e -> "PROVIDER_BOOKING_AUTO_CANCELLED".equals(e.getEventType())));
        service.notification(notification("2","pay-1"));
        assertThat(request.getStatus()).isEqualTo("PAYMENT_REVIEW");assertThat(request.getPaymentStatus()).isEqualTo("REFUND_REVIEW");
    }
    @Test void lateSuccessAfterAutoCancelIsRefundedToWallet(){
        paying();request.setPaymentStartedAt(Instant.now().minusSeconds(1000));service.expire(1L);
        when(wallets.refundLateCardPayment(eq(5L),any(),any(),any(),eq("pay-1"))).thenReturn(true);
        service.notification(notification("2","pay-1"));
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(request.getPaymentStatus()).isEqualTo("REFUNDED");
        assertThat(job.getPaymentStatus()).isEqualTo("REFUNDED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        verify(events).save(argThat(e -> "PAYMENT_REFUNDED_TO_WALLET".equals(e.getEventType())));
    }
    @Test void successAfterStartTimeIsRefundedAndBookingCancelled(){
        paying();job.setStartDatetime(java.time.LocalDateTime.now().minusDays(2));
        when(wallets.refundLateCardPayment(any(),any(),any(),any(),any())).thenReturn(true);
        service.notification(notification("2","pay-1"));
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(request.getPaymentStatus()).isEqualTo("REFUNDED");
        assertThat(request.getOutcomeReason()).isEqualTo("PAYMENT_NOT_USABLE");
    }
    @Test void paymentStillPendingBeforeFifteenMinutesIsKept(){
        paying();request.setPaymentStartedAt(Instant.now().minusSeconds(800));service.expire(1L);
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
    }
    @Test void successAfterFailedPaymentDoesNotConfirmReleasedCapacity(){
        paying();service.notification(notification("-2","pay-1"));service.cancel(5L,1L);assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        assertThat(service.paymentWindow(9L,1L,true).outcomeReason()).isEqualTo("CUSTOMER_CANCELLED");
        service.notification(notification("2","pay-1"));assertThat(request.getStatus()).isEqualTo("PAYMENT_REVIEW");
        assertThat(request.getPaymentStatus()).isEqualTo("REFUND_REVIEW");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
    }
    @Test void failedCardRetainsReservationAndCanStartNewCheckoutWithinFifteenMinuteWindow() {
        paying();var firstOrder=request.getPaymentOrderId();
        service.notification(notification("-2","failed-1"));
        var deadline=request.getConfirmationExpiresAt();assertThat(deadline).isAfter(Instant.now().plusSeconds(890));
        assertThat(request.getStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");
        assertThat(job.getJobStatus()).isEqualTo("AWAITING_PAYMENT");
        assertThat(service.paymentWindow(5L,1L,false).canPay()).isTrue();
        service.confirm(5L,1L,contact());assertThat(request.getPaymentOrderId()).isNotEqualTo(firstOrder);
        assertThat(request.getConfirmationExpiresAt()).isEqualTo(deadline);
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");assertThat(job.getPaymentStatus()).isEqualTo("PENDING");
        verify(bookings,times(1)).reserveRequestBooking(any(),any());
    }
    @Test void staleFailedOrderCannotFailNewAttemptAndLateOldSuccessRequiresReview() {
        paying();String oldOrder=request.getPaymentOrderId();service.notification(notification("-2","failure"));
        service.confirm(5L,1L,contact());
        when(requests.findIdByPaymentOrderId(oldOrder)).thenReturn(Optional.empty());
        var oldNotice=new BookingPaymentNotice();oldNotice.setRequestId(1L);oldNotice.setPaymentOrderId(oldOrder);
        when(notices.findFirstByPaymentOrderIdOrderByNoticeIdAsc(oldOrder)).thenReturn(Optional.of(oldNotice));
        var stale=new HashMap<>(notification("-2","failure-late"));stale.put("order_id",oldOrder);
        service.notification(stale);assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        stale.put("status_code","2");stale.put("payment_id","old-success");service.notification(stale);
        assertThat(request.getStatus()).isEqualTo("PAYMENT_REVIEW");assertThat(job.getPaymentStatus()).isEqualTo("PAID_REVIEW");
    }
    @Test void verifiedFailureResolvesUnknownPaymentAndPreservesOnlyRemainingDeadline() {
        // A booking already in reconciliation before the auto-cancel existed.
        paying();var deadline=request.getConfirmationExpiresAt();request.setStatus("PAYMENT_RECONCILIATION");
        service.notification(notification("-2","known-failure"));
        assertThat(request.getStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");
        assertThat(request.getConfirmationExpiresAt()).isAfter(deadline).isAfter(Instant.now().plusSeconds(890));
        assertThat(service.paymentWindow(5L,1L,false).canPay()).isTrue();
    }
    @Test void initialWindowIsTwoMinutesAndFailureAfterItWhilePendingStillOpensRetry() {
        paying();assertThat(request.getConfirmationExpiresAt()).isBefore(Instant.now().plusSeconds(121));
        request.setConfirmationExpiresAt(Instant.now().minusSeconds(5)); // 2 min ran out while PayHere was pending
        service.expire(1L);assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        service.notification(notification("-2","late-failure"));
        assertThat(request.getStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");
        assertThat(request.getConfirmationExpiresAt()).isAfter(Instant.now().plusSeconds(890));
        assertThat(request.getPaymentDeadlineLimit()).isAfterOrEqualTo(request.getConfirmationExpiresAt());
    }
    @Test void repeatedCardFailuresDoNotResetRetryWindowAndFailureAfterItExpires() {
        paying();service.notification(notification("-2","fail-1"));var retryDeadline=request.getConfirmationExpiresAt();
        service.confirm(5L,1L,contact());service.notification(notification("-2","fail-2"));
        assertThat(request.getConfirmationExpiresAt()).isEqualTo(retryDeadline);
        assertThat(request.getStatus()).isEqualTo("AWAITING_CUSTOMER_CONFIRMATION");
        service.confirm(5L,1L,contact());request.setConfirmationExpiresAt(Instant.now().minusSeconds(1));
        service.notification(notification("-2","fail-3"));
        assertThat(request.getStatus()).isEqualTo("EXPIRED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
    }
    @Test void retryWindowNeverRunsPastServiceStart() {
        job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        paying();service.notification(notification("-2","fail-1"));
        assertThat(request.getConfirmationExpiresAt()).isBefore(Instant.now().plusSeconds(301));
    }
    @Test void providerMayExtendUpToFiveHoursPastTheInitialDeadline() {
        accepted();
        assertThat(request.getPaymentDeadlineLimit()).isEqualTo(request.getConfirmationExpiresAt().plus(Duration.ofHours(5)));
        service.extendPaymentDeadline(9L,1L,request.getPaymentDeadlineLimit());
        assertThat(request.getConfirmationExpiresAt()).isEqualTo(request.getPaymentDeadlineLimit());
    }
    @Test void providerCanExtendUnpaidDeadlineIdempotentlyWithinLimitAndCancel() {
        accepted();assertThat(request.getConfirmationExpiresAt()).isAfter(Instant.now().plusSeconds(110));
        var deadline=request.getConfirmationExpiresAt().plusSeconds(300);
        service.extendPaymentDeadline(9L,1L,deadline);service.extendPaymentDeadline(9L,1L,deadline);
        assertThat(service.paymentWindow(5L,1L,false).confirmationExpiresAt()).isEqualTo(deadline);
        verify(events,times(2)).save(argThat(e -> "PAYMENT_DEADLINE_EXTENDED".equals(e.getEventType())));
        assertThatThrownBy(() -> service.extendPaymentDeadline(9L,1L,request.getPaymentDeadlineLimit().plusSeconds(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.extendPaymentDeadline(99L,1L,deadline)).isInstanceOf(ResourceNotFoundException.class);
        service.providerCancel(9L,1L);service.providerCancel(9L,1L);
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        assertThat(service.paymentWindow(9L,1L,true).outcomeReason()).isEqualTo("PROVIDER_CANCELLED");
    }
    @Test void unpaidTimeoutAutoCancelsButUnknownOrPaidPaymentsCannotCancelOrExtend() {
        accepted();request.setConfirmationExpiresAt(Instant.now().minusSeconds(1));
        assertThat(service.paymentWindow(5L,1L,false).canPay()).isFalse();assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        assertThat(service.paymentWindow(9L,1L,true).outcomeReason()).isEqualTo("CONFIRMATION_TIMEOUT");
        request.setStatus("PAYMENT_PENDING");request.setPaymentStatus("PENDING");request.setPaymentStartedAt(Instant.now());
        assertThatThrownBy(() -> service.extendPaymentDeadline(9L,1L,Instant.now().plusSeconds(900))).isInstanceOf(ConflictException.class);
        service.providerCancel(9L,1L);
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(request.getOutcomeReason()).isEqualTo("PROVIDER_CANCELLED");
        request.setStatus("CONFIRMED");request.setPaymentStatus("PAID");
        assertThat(service.paymentWindow(9L,1L,true).canCancel()).isFalse();
    }
    @Test void chargebackIsNotOverwrittenByLaterSuccess(){
        paying();service.notification(notification("2","pay-1"));service.notification(notification("-3","pay-1"));
        service.notification(notification("2","pay-1"));assertThat(job.getPaymentStatus()).isEqualTo("CHARGEDBACK");
    }
    @Test void codeAttemptsPersistAndLockAtFiveWithoutStateChange(){
        paying();service.notification(notification("2","pay-1"));job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC));
        String wrong=codes.decrypt(request.getStartCode()).equals("0000")?"0001":"0000";
        for(int i=0;i<5;i++)assertThat(service.verifyStartCode(9L,70L,wrong).successful()).isFalse();
        assertThat(request.getStartAttempts()).isEqualTo(5);assertThat(service.verifyStartCode(9L,70L,codes.decrypt(request.getStartCode())).status()).isEqualTo("CODE_LOCKED");
        assertThat(request.getStatus()).isEqualTo("CONFIRMED");
    }
    @Test void startCodeAfterAutoCancelGetsAMachineReadable409AndAutoCancelNotifiesBothSides(){
        paying();service.notification(notification("2","pay-1"));job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC));
        String startCode=service.customerCodes(5L,70L).code();
        var rules=mock(AutoCancelRules.class);when(rules.autoCancelled(70L)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"autoCancel",rules);
        clearInvocations(events);
        service.autoCancelConfirmed(request,99L);
        assertThat(request.getStatus()).isEqualTo("CANCELLED");assertThat(job.getJobStatus()).isEqualTo("CANCELLED");
        assertThat(request.getStartCode()).isNull();
        var saved=org.mockito.ArgumentCaptor.forClass(com.jobhub.entity.job.BookingDispatchEvent.class);
        verify(events,atLeast(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(e -> e.getUserId()+":"+e.getEventType())
                .contains("5:BOOKING_AUTO_CANCELLED","99:PROVIDER_BOOKING_AUTO_CANCELLED").doesNotContain("5:BOOKING_CANCELLED");
        assertThatThrownBy(() -> service.verifyStartCode(9L,70L,startCode)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("cancelled automatically").extracting("code").isEqualTo("BOOKING_AUTO_CANCELLED");
        assertThat(job.getActualStartDatetime()).isNull();
    }
    @Test void legacyCodeRefreshKeepsFailedAttemptsAndExpiry() {
        paying();service.notification(notification("2","pay-1"));job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC));
        request.setStartCode(codes.encrypt("012345"));request.setStartAttempts(3);var expiry=request.getCodeExpiresAt();
        var current=service.customerCodes(5L,70L);assertThat(current.code()).matches("[0-9]{4}");
        assertThat(service.customerCodes(5L,70L).code()).isEqualTo(current.code());
        assertThat(request.getStartAttempts()).isEqualTo(3);assertThat(current.expiresAt()).isEqualTo(expiry);
        assertThat(service.verifyStartCode(9L,70L,current.code()).successful()).isTrue();
    }
    @Test void startNeedsCodeButCompletionNeedsOnlyOwningCustomerConfirmation(){
        paying();service.notification(notification("2","pay-1"));job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC));
        String startCode=service.customerCodes(5L,70L).code();
        assertThatThrownBy(() -> service.requestCompletion(9L,70L)).isInstanceOf(ConflictException.class);
        assertThat(service.verifyStartCode(9L,70L,startCode).successful()).isTrue();assertThat(job.getActualStartDatetime()).isNotNull();
        assertThatThrownBy(() -> service.customerCodes(5L,70L)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.confirmCompletion(5L,70L)).isInstanceOf(ConflictException.class);
        assertThat(service.requestCompletion(9L,70L).status()).isEqualTo("AWAITING_COMPLETION_CONFIRMATION");
        var endedAt=job.getActualEndDatetime();assertThat(endedAt).isNotNull();
        service.requestCompletion(9L,70L);assertThat(job.getActualEndDatetime()).isEqualTo(endedAt);
        var finished=service.get(5L,request.getRequestId());
        assertThat(finished.actualStartedAt()).isNotNull();
        assertThat(finished.actualFinishedAt()).isAfterOrEqualTo(finished.actualStartedAt());
        assertThat(finished.completionConfirmedAt()).isNull();
        assertThat(finished.marketId()).isEqualTo(1L);
        assertThat(finished.marketTimezone()).isEqualTo("UTC");
        assertThat(finished.startDatetime()).isEqualTo(job.getStartDatetime());
        assertThat(finished.expectedEndDatetime()).isEqualTo(job.getExpectedEndDatetime());
        assertThat(finished.startDatetimeUtc()).isEqualTo(job.getStartDatetime().toInstant(ZoneOffset.UTC));
        assertThat(finished.expectedEndDatetimeUtc()).isEqualTo(job.getExpectedEndDatetime().toInstant(ZoneOffset.UTC));
        assertThat(service.confirmCompletion(5L,70L).status()).isEqualTo("COMPLETED");
        var confirmedAt=job.getCompletionConfirmedAt();assertThat(confirmedAt).isNotNull();
        assertThat(service.confirmCompletion(5L,70L).successful()).isTrue();
        assertThat(job.getCompletionConfirmedAt()).isEqualTo(confirmedAt);
        var completed=service.get(5L,request.getRequestId());
        assertThat(completed.completionConfirmedAt()).isEqualTo(confirmedAt);
        assertThat(completed.actualFinishedAt()).isEqualTo(finished.actualFinishedAt());
        assertThat(service.requestCompletion(9L,70L).status()).isEqualTo("COMPLETED");
        assertThat(job.getActualEndDatetime()).isEqualTo(endedAt);
        assertThat(job.getPaymentStatus()).isEqualTo("SETTLED");
        service.notification(notification("2","pay-1"));
        assertThat(job.getPaymentStatus()).isEqualTo("SETTLED");
        verify(events,times(2)).save(argThat(e -> "COMPLETION_REQUESTED".equals(e.getEventType())));
        verify(events,times(2)).save(argThat(e -> "BOOKING_COMPLETED".equals(e.getEventType())));
    }
    @Test void anotherCustomerOrProviderCannotCompleteSomeoneElsesService(){
        paying();service.notification(notification("2","pay-1"));
        job.setStartDatetime(LocalDateTime.now(ZoneOffset.UTC));service.verifyStartCode(9L,70L,codes.decrypt(request.getStartCode()));
        var stranger=new ServiceProvider();stranger.setServiceProviderId(22L);when(providers.findByUserId(99L)).thenReturn(Optional.of(stranger));
        assertThatThrownBy(() -> service.requestCompletion(99L,70L)).isInstanceOf(ResourceNotFoundException.class);
        service.requestCompletion(9L,70L);
        assertThatThrownBy(() -> service.confirmCompletion(99L,70L)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(request.getStatus()).isEqualTo("AWAITING_COMPLETION_CONFIRMATION");
        assertThatThrownBy(() -> service.resetCode(100L,70L,"No completion code should be generated")).isInstanceOf(ConflictException.class);
    }
    @Test void paidStartCodeCannotBeReadBeforeWindowOrByAnotherCustomer(){
        paying();service.notification(notification("2","pay-1"));
        assertThatThrownBy(() -> service.customerCodes(5L,70L)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.customerCodes(99L,70L)).isInstanceOf(ResourceNotFoundException.class);
    }
    @Test void adminResetReplacesLockedCodeWithoutBypassingCustomerVerification(){
        paying();service.notification(notification("2","pay-1"));String old=request.getStartCode();request.setStartAttempts(5);
        service.resetCode(100L,70L,"Customer identified via support ticket 123");
        assertThat(request.getStartAttempts()).isZero();assertThat(request.getStartCode()).isNotEqualTo(old);
        assertThat(request.getStatus()).isEqualTo("CONFIRMED");verify(audit).record(eq(100L),eq("BOOKING_CODE_RESET"),anyString(),eq(1L),isNull(),any());
    }
    @Test void manualUnpaidReviewReleasesCapacityButRecordedSuccessBlocksIt(){
        paying();when(notices.existsByRequestIdAndStatusCode(1L,"2")).thenReturn(true);
        assertThatThrownBy(() -> service.resolveUnpaid(100L,1L,"Merchant dashboard checked")).isInstanceOf(ConflictException.class);
        when(notices.existsByRequestIdAndStatusCode(1L,"2")).thenReturn(false);
        service.resolveUnpaid(100L,1L,"Merchant dashboard order verified unpaid");
        assertThat(job.getJobStatus()).isEqualTo("CANCELLED");assertThat(request.getStatus()).isEqualTo("PAYMENT_FAILED");
        verify(audit).record(eq(100L),eq("BOOKING_PAYMENT_REVIEWED_UNPAID"),anyString(),eq(1L),any(),any());
    }
    @Test void offeredPriceChangeDoesNotBecomeCustomerPayment(){
        create();job.setExpectedAmount(new BigDecimal("1500"));
        assertThatThrownBy(() -> service.accept(9L,1L)).isInstanceOf(ConflictException.class);
        assertThat(request.getJobId()).isNull();assertThat(stored.get(0).getStatus()).isEqualTo("PENDING");
        verify(checkout,never()).checkout(any(),any(),any());
    }
    @Test void commissionChangeWithUnchangedFareCannotSilentlyReduceProviderEarnings(){
        create();job.setPlatformFeePercentage(new BigDecimal("10"));job.setPlatformFee(new BigDecimal("100"));job.setProviderEarnings(new BigDecimal("900"));
        assertThatThrownBy(() -> service.accept(9L,1L)).isInstanceOf(ConflictException.class);
        assertThat(request.getJobId()).isNull();assertThat(stored.get(0).getStatus()).isEqualTo("PENDING");
        verify(checkout,never()).checkout(any(),any(),any());
    }

    // --- Genie Business (Dialog Pay) ---
    com.jobhub.payments.GenieBookingCheckout genie;
    void useGenie(){
        genie=mock(com.jobhub.payments.GenieBookingCheckout.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"genie",genie);
    }
    void payingWithGenie(){
        accepted();useGenie();
        when(genie.selected()).thenReturn(true);when(genie.fundingMode()).thenReturn("GENIE_SANDBOX");
        when(genie.checkout(any(),any(),any(),anyBoolean())).thenReturn(new Checkout("https://transaction.uat.geniebiz.lk/tx-1",Map.of("transactionId","tx-1"),
                "PAYMENT_PENDING","GENIE",Checkout.REDIRECT,"https://api.example.test/api/v1/payments/genie/return"));
        service.confirm(5L,1L,contact());
    }
    void genieSays(String id,String state,long cents,String localId){
        when(genie.fetch(id)).thenReturn(new com.jobhub.payments.GenieBookingCheckout.Transaction(id,state,cents,"LKR",localId,null,"card_payments","VISA"));
    }
    @Test void selectedGenieStartsCheckoutAndConfirmedTransactionPaysBooking(){
        payingWithGenie();
        verify(checkout,never()).checkout(any(),any(),any());
        assertThat(request.getPaymentFundingMode()).isEqualTo("GENIE_SANDBOX");assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        genieSays("tx-1","CONFIRMED",100000,request.getPaymentOrderId());service.genieNotification("tx-1");
        assertThat(request.getStatus()).isEqualTo("CONFIRMED");assertThat(job.getPaymentStatus()).isEqualTo("PAID");
        assertThat(request.getGatewayPaymentId()).isEqualTo("tx-1");
    }
    @Test void geniePendingStateOrWrongAmountDoesNotPay(){
        payingWithGenie();
        genieSays("tx-1","QR_CODE_GENERATED",100000,request.getPaymentOrderId());service.genieNotification("tx-1");
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        genieSays("tx-1","CONFIRMED",100,request.getPaymentOrderId());
        assertThatIllegalArgumentException().isThrownBy(() -> service.genieNotification("tx-1"));
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");assertThat(job.getPaymentStatus()).isEqualTo("PENDING");
    }
    @Test void genieRefundAndUnrelatedTransactionsAreIgnoredAndFailureOpensRetry(){
        payingWithGenie();
        genieSays("tx-1","REFUNDED",100000,request.getPaymentOrderId());service.genieNotification("tx-1");
        genieSays("tx-2","CONFIRMED",100000,"some-shop-order");service.genieNotification("tx-2");
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");verify(notices,never()).saveAndFlush(any());
        genieSays("tx-1","FAILED",100000,request.getPaymentOrderId());service.genieNotification("tx-1");
        assertThat(request.getPaymentStatus()).isEqualTo("FAILED");assertThat(request.getStatus()).isNotEqualTo("PAYMENT_PENDING");
    }
    @Test void gatewayCannotPayAnotherGatewaysOrder(){
        payingWithGenie();
        assertThatThrownBy(() -> service.notification(notification("2","pay-1"))).isInstanceOf(ConflictException.class);
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
    }
    @Test void genieNoticeCannotPayPayHereOrder(){
        paying();useGenie();genieSays("tx-9","CONFIRMED",100000,request.getPaymentOrderId());
        assertThatThrownBy(() -> service.genieNotification("tx-9")).isInstanceOf(ConflictException.class);
        assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
    }
    @Test void customerRefreshReadsOutcomeFromGenie(){
        payingWithGenie();when(requests.findById(1L)).thenAnswer(i -> Optional.of(request));
        assertThatThrownBy(() -> service.refreshPayment(6L,1L)).isInstanceOf(ResourceNotFoundException.class);
        genieSays("tx-1","CONFIRMED",100000,request.getPaymentOrderId());
        assertThat(service.refreshPayment(5L,1L).status()).isEqualTo("CONFIRMED");
        service.refreshPayment(5L,1L);verify(genie,times(1)).fetch("tx-1");
    }

    // --- Genie saved cards ---
    com.jobhub.service.finance.GenieCardService genieCards;
    void savedCardsReady(){
        accepted();useGenie();genieCards=mock(com.jobhub.service.finance.GenieCardService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"genieCards",genieCards);
        when(genie.selected()).thenReturn(true);lenient().when(genie.fundingMode()).thenReturn("GENIE_SANDBOX");
        lenient().when(genieCards.ownerOf(5L,"card-1")).thenReturn("cust-1");
    }
    void charged(String state,String url){
        when(genie.chargeSavedCard(any(),any(),eq("cust-1"),eq("card-1"),any())).thenAnswer(i -> new com.jobhub.payments.GenieBookingCheckout.SavedCardCharge("tx-5",
                state==null?null:new com.jobhub.payments.GenieBookingCheckout.Transaction("tx-5",state,100000L,"LKR",request.getPaymentOrderId(),url,"card_payments","VISA")));
    }
    @Test void savedCardChargedDirectlyConfirmsBookingWithoutAPage(){
        savedCardsReady();charged("CONFIRMED","https://transaction.uat.geniebiz.lk/tx-5");
        genieSaysLater("tx-5","CONFIRMED");
        var c=service.confirmSavedCard(5L,1L,"card-1","203.0.113.7");
        assertThat(c.launchMode()).isEqualTo(Checkout.NONE);assertThat(c.status()).isEqualTo("CONFIRMED");
        assertThat(request.getStatus()).isEqualTo("CONFIRMED");assertThat(request.getPaymentFundingMode()).isEqualTo("GENIE_SANDBOX");
        verify(genie).chargeSavedCard(any(),any(),eq("cust-1"),eq("card-1"),eq("203.0.113.7"));
    }
    @Test void savedCardNeedingBankStepReturnsGeniePage(){
        savedCardsReady();charged("QR_CODE_GENERATED","https://transaction.uat.geniebiz.lk/tx-5?t=x");
        when(genie.returnUrl()).thenReturn("https://api.example.test/api/v1/payments/genie/return");
        var c=service.confirmSavedCard(5L,1L,"card-1",null);
        assertThat(c.launchMode()).isEqualTo(Checkout.REDIRECT);assertThat(c.actionUrl()).endsWith("tx-5?t=x");
        assertThat(c.fields()).containsEntry("transactionId","tx-5");assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        assertThat(service.confirmSavedCard(5L,1L,"card-1",null).launchMode()).isEqualTo(Checkout.REDIRECT);
        verify(genie,times(1)).chargeSavedCard(any(),any(),any(),any(),any());
    }
    @Test void failedChargeCallKeepsOrderOpenForLaterOutcome(){
        savedCardsReady();charged(null,null);
        var c=service.confirmSavedCard(5L,1L,"card-1",null);
        assertThat(c.launchMode()).isEqualTo(Checkout.NONE);assertThat(request.getStatus()).isEqualTo("PAYMENT_PENDING");
        assertThat(request.getPaymentOrderId()).startsWith("BR-");
    }
    @Test void declinedSavedCardReopensConfirmation(){
        savedCardsReady();charged("FAILED",null);genieSaysLater("tx-5","FAILED");
        var c=service.confirmSavedCard(5L,1L,"card-1",null);
        assertThat(request.getPaymentStatus()).isEqualTo("FAILED");assertThat(c.status()).isNotEqualTo("CONFIRMED");
    }
    @Test void anotherUsersCardOrNoGenieIsRefused(){
        savedCardsReady();when(genieCards.ownerOf(5L,"card-x")).thenThrow(new ResourceNotFoundException("Saved card not found"));
        assertThatThrownBy(() -> service.confirmSavedCard(5L,1L,"card-x",null)).isInstanceOf(ResourceNotFoundException.class);
        verify(genie,never()).chargeSavedCard(any(),any(),any(),any(),any());
        when(genie.selected()).thenReturn(false);
        assertThatThrownBy(() -> service.confirmSavedCard(5L,1L,"card-1",null)).isInstanceOf(PaymentUnavailableException.class);
    }
    @Test void saveCardOptionTokenizesOnGenieCheckout(){
        savedCardsReady();when(genieCards.customerFor(5L)).thenReturn("cust-1");
        when(genie.checkout(any(),any(),eq("cust-1"),eq(true))).thenReturn(new Checkout("https://g/tx",Map.of("transactionId","tx-6"),
                "PAYMENT_PENDING","GENIE",Checkout.REDIRECT,"https://r"));
        var c=contact();
        service.confirm(5L,1L,new Confirm(c.cardMethod(),c.firstName(),c.lastName(),c.email(),c.phone(),c.address(),c.city(),c.country(),true));
        verify(genie).checkout(any(),any(),eq("cust-1"),eq(true));
    }
    void genieSaysLater(String id,String state){
        lenient().when(genie.fetch(id)).thenAnswer(i -> new com.jobhub.payments.GenieBookingCheckout.Transaction(id,state,100000L,"LKR",request.getPaymentOrderId(),null,"card_payments","VISA"));
    }

    private BookingRequest activeRow(long id,String status) {
        var r=new BookingRequest();r.setRequestId(id);r.setUserId(5L);r.setStatus(status);r.setMarketId(1L);r.setCurrencyCode("LKR");
        try{r.setPayloadJson(mapper.writeValueAsString(input));}catch(Exception e){throw new IllegalStateException(e);}return r;
    }
    @Test void activeCollectionIsReadOnlyPagedAndCarriesEventCursorReadFirst() {
        var ev=new BookingDispatchEvent();ev.setEventId(41L);
        when(events.findTopByUserIdOrderByEventIdDesc(5L)).thenReturn(Optional.of(ev));
        var rows=List.of(activeRow(3,"MATCHING"),activeRow(8,"PAYMENT_PENDING"),activeRow(9,"PAYMENT_RECONCILIATION"));
        when(requests.findByUserIdAndStatusInAndRequestIdGreaterThanOrderByRequestIdAsc(eq(5L),eq(BookingRequestService.ACTIVE_STATUSES),eq(0L),any()))
                .thenReturn(rows);
        var page=service.active(5L,null,2);
        org.junit.jupiter.api.Assertions.assertEquals(List.of(3L,8L),page.items().stream().map(View::requestId).toList());
        org.junit.jupiter.api.Assertions.assertEquals(41L,page.eventCursor());
        org.junit.jupiter.api.Assertions.assertNotNull(page.nextCursor());
        var order=inOrder(events,requests);
        order.verify(events).findTopByUserIdOrderByEventIdDesc(5L);
        order.verify(requests).findByUserIdAndStatusInAndRequestIdGreaterThanOrderByRequestIdAsc(any(),any(),any(),any());
        verify(requests,never()).lockById(any());verify(requests,never()).save(any());
        var tail=List.of(activeRow(9,"PAYMENT_RECONCILIATION"));
        when(requests.findByUserIdAndStatusInAndRequestIdGreaterThanOrderByRequestIdAsc(eq(5L),any(),eq(8L),any())).thenReturn(tail);
        var second=service.active(5L,page.nextCursor(),2);
        org.junit.jupiter.api.Assertions.assertEquals(List.of(9L),second.items().stream().map(View::requestId).toList());
        org.junit.jupiter.api.Assertions.assertNull(second.nextCursor());
    }
    @Test void activeRejectsBadCursorAndLimit() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,() -> service.active(5L,"not-a-cursor",10));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,() -> service.active(5L,null,0));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,() -> service.active(5L,null,101));
    }
    @Test void batchReturnsOwnedRowsAndReportsForeignOrUnknownAsNotFound() {
        when(events.findTopByUserIdOrderByEventIdDesc(5L)).thenReturn(Optional.empty());
        var owned=List.of(activeRow(8,"COMPLETED"));
        when(requests.findAllByUserIdAndRequestIdIn(eq(5L),any())).thenReturn(owned);
        var out=service.batch(5L,List.of(8L,99L,8L));
        org.junit.jupiter.api.Assertions.assertEquals(List.of(8L),out.items().stream().map(View::requestId).toList());
        org.junit.jupiter.api.Assertions.assertEquals(List.of(99L),out.notFound());
        org.junit.jupiter.api.Assertions.assertEquals(0L,out.eventCursor());
        verify(requests,never()).lockById(any());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,() -> service.batch(5L,List.of()));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,() -> service.batch(5L,java.util.stream.LongStream.rangeClosed(1,51).boxed().toList()));
    }
}
