package com.jobhub.service.customer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.customer.CustomerDiscoveryApi.*;
import com.jobhub.dto.job.*;
import com.jobhub.dto.job.BookingRequestsApi.*;
import com.jobhub.entity.job.*;
import com.jobhub.entity.provider.ServiceOption;
import com.jobhub.exception.*;
import com.jobhub.payments.FundingModes;
import com.jobhub.payments.GenieBookingCheckout;
import com.jobhub.payments.PayHereBookingCheckout;
import com.jobhub.repository.auth.UserRepository;
import com.jobhub.repository.job.*;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
public class BookingRequestService {
    private final BookingRequestRepository requests;
    private final BookingOfferRepository offers;
    private final BookingRequestPolicyRepository policies;
    private final BookingDispatchEventRepository events;
    private final BookingPaymentNoticeRepository notices;
    private final ServiceOptionRepository options;
    private final ServiceProviderRepository providers;
    private final MarketRepository markets;
    private final UserRepository users;
    private final JobRepository jobs;
    private final CustomerDiscoveryService discovery;
    private final CustomerBookingService bookings;
    private final PayHereBookingCheckout checkout;
    private final BookingCodeCipher codes;
    private final ObjectMapper mapper;
    private final com.jobhub.service.audit.AuditService audit;
    private final com.jobhub.service.finance.WalletService wallets;
    private final com.jobhub.payments.PaymentGateway paymentGateway;
    private final com.jobhub.repository.finance.PaymentInstrumentRepository instruments;
    private final LiveTrackingService tracking;
    private final ServiceCustomFieldRepository customFields;
    private final ProviderRotation rotation;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.context.ApplicationEventPublisher publisher;
    /** After the first failed payment attempt the customer gets one fresh retry window; later failures never reset it. */
    /** Time to pay again after the first failed attempt (counted from the failure, capped at service start). */
    @org.springframework.beans.factory.annotation.Value("${booking.payment.retry-window-minutes:30}")
    long paymentRetryMinutes=30;
    /** How far past the initial payment deadline the accepted provider may extend it (capped at service start). */
    @org.springframework.beans.factory.annotation.Value("${booking.payment.provider-extension-minutes:300}")
    long providerExtensionMinutes=300;
    /** How long the booking's own provider is rung for an extension (first round only). */
    @org.springframework.beans.factory.annotation.Value("${booking.extension.same-provider-ring-seconds:120}")
    long extensionRingSeconds=120;
    // Optional collaborators (field-injected so existing constructors and tests stay unchanged).
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.market.RefundPolicyService refundPolicies;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.repository.market.MarketServiceOfferingRepository marketOfferings;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AutoCancelRules autoCancel;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.NotificationService notifications;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private GenieBookingCheckout genie;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.finance.GenieCardService genieCards;

    private boolean genieSelected() {return genie!=null && genie.selected();}

    private void requireCardReady() {
        if(paymentGateway.isMock()) paymentGateway.requireEnabled();
        else if(genieSelected()) genie.requireReady();
        else checkout.requireReady();
    }

    @Transactional
    public Policy setPolicy(Long optionId, Policy input) {
        var option=options.findLockedById(optionId).orElseThrow(() -> new ResourceNotFoundException("Option not found"));
        if(input.enabled()) {
            requireSupported(option); codes.requireReady();
            if(!option.getAllowedPaymentMethods().contains("WALLET"))requireCardReady();
        }
        var p=policies.findById(optionId).orElseGet(BookingRequestPolicy::new);
        p.setOptionId(optionId); p.setEnabled(input.enabled()); p.setMinimumNoticeMinutes(input.minimumNoticeMinutes());
        option.setMinimumNoticeMinutes(input.minimumNoticeMinutes());
        p.setOfferTimeoutSeconds(input.offerTimeoutSeconds()); p.setConfirmationTimeoutSeconds(input.confirmationTimeoutSeconds());
        p.setMatchingTimeoutSeconds(input.matchingTimeoutSeconds()); p.setMaximumRadiusKm(input.maximumRadiusKm());
        if(input.offerGroupSize()!=null)p.setOfferGroupSize(input.offerGroupSize());
        policies.save(p); return policyView(p);
    }
    @Transactional(readOnly=true)
    public Policy policy(Long optionId) {
        if(!options.existsById(optionId)) throw new ResourceNotFoundException("Option not found");
        var p=policies.findById(optionId).orElseGet(BookingRequestPolicy::new);
        return policyView(p);
    }
    private Policy policyView(BookingRequestPolicy p) {
        return new Policy(p.isEnabled(),p.getMinimumNoticeMinutes(),p.getOfferTimeoutSeconds(),
                p.getConfirmationTimeoutSeconds(),p.getMatchingTimeoutSeconds(),p.getMaximumRadiusKm(),p.getOfferGroupSize());
    }
    @Transactional
    public View create(Long userId,String key,Create input) {
        return createRound(userId,key,input,null,Set.of(),Set.of(),null,null,null);
    }
    @Transactional
    public View retry(Long userId,Long id,String key) {return retry(userId,id,key,null);}
    /**
     * Explicit customer retry: keep the old round/history and re-run current discovery. extraAmount (LKR, optional)
     * is the total extra offered to providers this time; null keeps the previous round's extra (see ExtraPayService).
     */
    @Transactional
    public View retry(Long userId,Long id,String key,java.math.BigDecimal extraAmount) {
        users.lockById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        var source=owned(userId,id);
        if(!"OPEN_REQUEST".equals(source.getSelectionMode()) || !"UNMATCHED".equals(source.getStatus()) || source.getJobId()!=null)
            throw new ConflictException("Only an unmatched OPEN_REQUEST without a booking can be retried");
        if(source.getExtendsJobId()!=null) requireExtendable(source.getExtendsJobId(),false);
        var sourceInput=read(source.getPayloadJson(),Create.class);
        java.math.BigDecimal extra=source.getExtraAmount();
        if(extraAmount!=null || extra!=null) {
            var policy=policies.findById(source.getOptionId()).orElse(null);
            extra=ExtraPayService.extraFor(policy,basePrice(userId,sourceInput),source.getExtraAmount(),extraAmount);
        }
        var excluded=new HashSet<Long>();var contacted=new HashSet<Long>();var visited=new HashSet<Long>();
        var round=source;
        while(round!=null && visited.add(round.getRequestId())) {
            for(var offer:offers.findAllByRequestIdOrderByOfferIdAsc(round.getRequestId())) {
                contacted.add(offer.getProviderId());
                if("DECLINED".equals(offer.getStatus()) || offer.getExpiresAt()!=null && offer.getExpiresAt().plusSeconds(120).isAfter(Instant.now()))
                    excluded.add(offer.getProviderId());
            }
            round=round.getRetryOfRequestId()==null?null:requests.findById(round.getRetryOfRequestId())
                    .filter(r -> userId.equals(r.getUserId())).orElseThrow(() -> new ConflictException("Retry history is invalid"));
        }
        // An extension's later rounds search every provider (the same provider was rung first).
        return createRound(userId,key,sourceInput,id,excluded,contacted,extra,source.getExtendsJobId(),null);
    }
    /**
     * Extends a paid booking (waiting to start or in progress, before its end) by whole hours from its current end.
     * Priced like a new booking. The booking's own provider is rung first (and only); if they decline, do not answer
     * or are busy, the request ends UNMATCHED and the customer may search other providers with retry. A paid
     * extension cannot be cancelled by the customer; with the same provider it starts automatically, without a start
     * code (BookingExtensionService).
     */
    @Transactional
    public View extend(Long userId,Long jobId,String key,Extend in) {
        users.lockById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        var replay=key==null?null:requests.findByUserIdAndIdempotencyKey(userId,key).filter(e -> jobId.equals(e.getExtendsJobId())).orElse(null);
        if(replay!=null) return view(replay);
        var parent=requests.findByJobId(jobId).filter(p -> userId.equals(p.getUserId()))
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        requireExtendable(jobId,true);
        if(!"OPEN_REQUEST".equals(parent.getSelectionMode()))
            throw new ConflictException("Only bookings found by searching can be extended","BOOKING_NOT_EXTENDABLE");
        var job=jobs.findById(jobId).orElseThrow();
        if(job.getSchedulingModel()!=null && !"TIME_BASED".equals(job.getSchedulingModel()) || job.getExpectedEndDatetime()==null)
            throw new ConflictException("Only time-booked services can be extended","BOOKING_NOT_EXTENDABLE");
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        if(!LocalDateTime.now(zone).isBefore(job.getExpectedEndDatetime()))
            throw new ConflictException("This booking has already reached its end time","BOOKING_NOT_EXTENDABLE");
        for(var other:requests.findAllByExtendsJobIdOrderByRequestIdAsc(jobId)) {
            if(Set.of("MATCHING","AWAITING_CUSTOMER_CONFIRMATION","PAYMENT_PENDING","PAYMENT_RECONCILIATION").contains(other.getStatus()))
                throw new ConflictException("An extension of this booking is already being arranged","EXTENSION_IN_PROGRESS");
            if(Set.of("CONFIRMED","IN_PROGRESS","AWAITING_COMPLETION_CONFIRMATION","COMPLETED").contains(other.getStatus()))
                throw new ConflictException("This booking is already extended; extend booking "+other.getJobId()+" instead","ALREADY_EXTENDED");
        }
        var source=read(parent.getPayloadJson(),Create.class);var b=source.booking();
        LocalDateTime start=job.getExpectedEndDatetime(),end=start.plusHours(in.hours());
        var booking=new CreateBookingRequest(b.serviceTypeId(),b.optionId(),null,null,b.deliveryMode(),start,end,null,
                b.pickup(),b.destination(),b.providerLocationId(),b.meetingPoint(),b.customerNote(),b.answers(),
                in.paymentMethod()==null?b.paymentMethod():in.paymentMethod(),b.pricingSelections());
        var input=new Create(source.marketId(),booking,source.searchLocation(),source.radiusKm(),source.languages(),
                source.requiredSkillIds(),source.providerFilters());
        return createRound(userId,key,input,null,Set.of(),Set.of(),null,jobId,job.getAssignedServiceProviderId());
    }
    /** Every extension request of the customer's booking, oldest first. */
    @Transactional(readOnly=true)
    public List<View> extensions(Long userId,Long jobId) {
        requests.findByJobId(jobId).filter(p -> userId.equals(p.getUserId()))
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        return requests.findAllByExtendsJobIdOrderByRequestIdAsc(jobId).stream().map(this::view).toList();
    }
    /** The booking an extension continues: for a new extension paid and not finished; afterwards not cancelled. */
    private void requireExtendable(Long jobId,boolean forNew) {
        var parent=requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        var job=jobs.findById(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        if(forNew) {
            if(!Set.of("CONFIRMED","IN_PROGRESS").contains(parent.getStatus()) || !parent.getStatus().equals(job.getJobStatus())
                    || !paymentReady(job))
                throw new ConflictException("Only a paid booking that is waiting to start or in progress can be extended","BOOKING_NOT_EXTENDABLE");
        } else if(Set.of("CANCELLED","NO_SHOW_REVIEW").contains(parent.getStatus()) || "CANCELLED".equals(job.getJobStatus()))
            throw new ConflictException("The booking this extends was cancelled","BOOKING_NOT_EXTENDABLE");
    }
    /**
     * Same-provider extension reached its start: it starts without a code, and the part it continues is finished
     * (waiting for the customer's confirmation). Locks the extension first, then the earlier part.
     */
    void startExtension(BookingRequest r,Job job) {
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        var now=LocalDateTime.now(zone);
        r.setStatus("IN_PROGRESS");job.setJobStatus("IN_PROGRESS");job.setActualStartDatetime(now);r.setStartCode(null);
        Long providerUserId=providers.findById(job.getAssignedServiceProviderId()).orElseThrow().getUserId();
        event(r,r.getUserId(),null,"BOOKING_STARTED",null);
        event(r,providerUserId,null,"EXTENSION_STARTED",null);
        var parent=requests.lockByJobId(r.getExtendsJobId()).orElse(null);
        var parentJob=parent==null?null:jobs.lockPaymentJob(parent.getJobId()).orElse(null);
        if(parent==null || parentJob==null || !"IN_PROGRESS".equals(parent.getStatus()) || !"IN_PROGRESS".equals(parentJob.getJobStatus())) return;
        parent.setStatus("AWAITING_COMPLETION_CONFIRMATION");parentJob.setJobStatus("AWAITING_COMPLETION_CONFIRMATION");
        parentJob.setActualEndDatetime(now);
        event(parent,parent.getUserId(),null,"COMPLETION_REQUESTED",null);
        event(parent,providerUserId,null,"COMPLETION_REQUESTED",null);
    }
    /** An unpaid extension request whose booking was cancelled is stopped. */
    void cancelUnpaidExtension(BookingRequest r) {
        if(!Set.of("MATCHING","AWAITING_CUSTOMER_CONFIRMATION","UNMATCHED").contains(r.getStatus())) return;
        r.setOutcomeReason("PARENT_BOOKING_CANCELLED");
        stop(r,"CANCELLED");
    }
    /** The "add extra" choices for an unmatched request (not available once a provider was found). */
    @Transactional(readOnly=true)
    public ExtraPayOptions extraPayOptions(Long userId,Long id) {
        var r=owned(userId,id);
        var policy=policies.findById(r.getOptionId()).orElse(null);
        if(!"OPEN_REQUEST".equals(r.getSelectionMode()) || !"UNMATCHED".equals(r.getStatus()) || r.getJobId()!=null)
            return ExtraPayService.options(id,null,"LKR",null,r.getExtraAmount());
        return ExtraPayService.options(id,policy,"LKR",basePrice(userId,read(r.getPayloadJson(),Create.class)),r.getExtraAmount());
    }
    /** Booking price without any extra: the provider-less ADMIN-pricing estimate the wallet check also uses. */
    private java.math.BigDecimal basePrice(Long userId,Create input) {
        var quote=estimate(input,input.booking());
        if(!"LKR".equals(quote.currencyCode())) throw new IllegalArgumentException("Only LKR is supported");
        return quote.expectedAmount();
    }
    private View createRound(Long userId,String key,Create input,Long parent,Set<Long> excluded,Set<Long> contacted,
                             java.math.BigDecimal extra,Long extendsJobId,Long onlyProviderId) {
        if(key==null || key.isBlank() || key.length()>100) throw new IllegalArgumentException("Idempotency-Key of 1–100 characters is required");
        // Serialize all creates for this customer, including concurrent retries before a row exists.
        users.lockById(userId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        String payload=write(input), fingerprint=sha256(payload+(parent==null?"":"|retry:"+parent)
                +(extra==null?"":"|extra:"+extra.toPlainString())+(extendsJobId==null?"":"|extends:"+extendsJobId));
        var existing=requests.findByUserIdAndIdempotencyKey(userId,key);
        if(existing.isPresent()) {
            if(!fingerprint.equals(existing.get().getPayloadHash())) throw new ConflictException("Idempotency key was used with different inputs");
            return view(existing.get());
        }
        var b=input.booking();
        if(requests.existsByUserIdAndOptionIdAndStatusIn(userId,b.optionId(),
                Set.of("MATCHING","AWAITING_CUSTOMER_CONFIRMATION","PAYMENT_PENDING","PAYMENT_RECONCILIATION")))
            throw new ConflictException("Resolve or cancel the existing active request for this option before creating another");
        var option=options.findByOptionIdAndServiceProviderTypeId(b.optionId(),b.serviceTypeId())
                .filter(o -> o.activeForService(b.serviceTypeId())).orElseThrow(() -> new ResourceNotFoundException("Active option not found"));
        requireSupported(option); codes.requireReady();
        if("CARD".equals(b.paymentMethod()))requireCardReady();
        var policy=policies.findById(option.getOptionId()).filter(BookingRequestPolicy::isEnabled)
                .orElseThrow(() -> new ConflictException("Booking requests are not enabled for this option"));
        if(!Set.of("CARD","WALLET").contains(b.paymentMethod()==null?"":b.paymentMethod()))
            throw new IllegalArgumentException("Booking requests require CARD or WALLET");
        if(b.providerIds()!=null && !b.providerIds().isEmpty()) throw new IllegalArgumentException("This MVP supports one provider per request");
        boolean direct="DIRECT_REQUEST".equals(option.getProviderSelectionMode());
        if(direct != (b.providerId()!=null)) throw new IllegalArgumentException("DIRECT_REQUEST requires providerId; OPEN_REQUEST must omit it");
        bookings.validateRequestFields(userId,b);
        var market=markets.findById(input.marketId()).orElseThrow(() -> new ResourceNotFoundException("Market not found"));
        ZoneId zone=ZoneId.of(market.getTimezone());
        if("WALLET".equals(b.paymentMethod()))requireWalletCovers(userId,input,b,extra);
        boolean route="ROUTE_BASED".equals(option.getSchedulingModel());
        LocalDateTime start=route?b.requestedPickupTime():b.startDatetime();
        Instant starts=start.atZone(zone).toInstant();
        // Older policies may hold a longer notice than the option; the stricter one wins. An extension starts at the
        // end of a booking already under way, so no notice applies.
        if(extendsJobId==null)
            BookingNoticeService.require(starts,Math.max(BookingNoticeService.minutes(option),policy.getMinimumNoticeMinutes()));
        BigDecimal radius=input.radiusKm()==null?policy.getMaximumRadiusKm():input.radiusKm();
        if(radius.compareTo(policy.getMaximumRadiusKm())>0) throw new IllegalArgumentException("Search radius exceeds option policy");
        Point location=null;
        if(!route && !"ONLINE".equals(b.deliveryMode())) {
            if("PROVIDER_TO_CUSTOMER".equals(b.deliveryMode()) && b.meetingPoint()!=null)
                location=new Point(b.meetingPoint().latitude(),b.meetingPoint().longitude());
            else location=input.searchLocation();
        }
        // Pricing choices must also constrain dispatch so every offered provider supports them.
        var filters=new ArrayList<ProviderFilter>(input.providerFilters()==null?List.of():input.providerFilters());
        if(b.pricingSelections()!=null) for(var selection:b.pricingSelections()) {
            var filter=filters.stream().filter(f -> f.fieldId().equals(selection.fieldId())).findFirst();
            var exact=mapper.createArrayNode().add(selection.choiceValue());
            if(filter.isPresent() && !exact.equals(filter.get().value()))
                throw new IllegalArgumentException("Pricing choices must match the single selected provider filter value");
            if(filter.isEmpty()) filters.add(new ProviderFilter(selection.fieldId(),exact,null,null));
        }
        var search=new Search(input.marketId(),b.serviceTypeId(),b.optionId(),b.deliveryMode(),start.atZone(zone).toOffsetDateTime(),
                route?null:b.expectedEndDatetime().atZone(zone).toOffsetDateTime(),location,
                route?new Point(b.pickup().latitude(),b.pickup().longitude()):null,
                route?new Point(b.destination().latitude(),b.destination().longitude()):null,
                radius,input.languages(),input.requiredSkillIds(),0,100,filters);
        Long target=onlyProviderId!=null?onlyProviderId:direct?b.providerId():null;
        var matches=(target!=null?discovery.searchForProvider(userId,search,target):discovery.search(userId,search)).candidates().stream()
                .filter(c -> target==null || target.equals(c.providerId()))
                .filter(c -> b.providerLocationId()==null || b.providerLocationId().equals(c.providerLocationId())).toList();
        var unique=new LinkedHashMap<Long,Candidate>(); matches.forEach(c -> unique.putIfAbsent(c.providerId(),c));
        var eligible=unique.values().stream().filter(c -> !excluded.contains(c.providerId())).toList();
        // Providers who travel to the customer inside their own declared area all qualify equally, so they are rung in
        // rating-weighted rotation; routes keep nearest-first because pickup distance matters there.
        Map<Long,Integer> rank=new HashMap<>();
        if(!route && "PROVIDER_TO_CUSTOMER".equals(b.deliveryMode())) {
            var ordered=rotation.order(b.optionId(),eligible.stream().map(Candidate::providerId).toList(),Instant.now());
            for(int i=0;i<ordered.size();i++) rank.put(ordered.get(i),i);
        }
        var candidates=eligible.stream()
                .sorted(Comparator.<Candidate,Boolean>comparing(c -> contacted.contains(c.providerId()))
                        .thenComparing(c -> rank.getOrDefault(c.providerId(),0)))
                .toList();
        var request=new BookingRequest(); request.setUserId(userId); request.setIdempotencyKey(key); request.setPayloadHash(fingerprint);
        request.setMarketId(input.marketId()); request.setOptionId(b.optionId()); request.setSelectionMode(option.getProviderSelectionMode());
        request.setPayloadJson(payload); request.setCandidatesJson(write(candidates)); request.setStatus("MATCHING"); request.setPaymentStatus("NOT_STARTED");
        request.setRetryOfRequestId(parent); request.setExtraAmount(extra); request.setExtendsJobId(extendsJobId);
        request.setExpiresAt(Instant.now().plusSeconds(policy.getMatchingTimeoutSeconds()));
        requests.saveAndFlush(request);
        dispatch(request,policy);
        return view(request);
    }
    /** Fail fast with INSUFFICIENT_WALLET_FUNDS before any provider is contacted. Uses the provider-less
     *  estimate (ADMIN pricing); confirm-wallet still reserves against the accepted booking price. */
    private void requireWalletCovers(Long userId,Create input,CreateBookingRequest b,java.math.BigDecimal extra) {
        var quote=estimate(input,b);
        wallets.requireAvailable(userId,quote.currencyCode(),extra==null?quote.expectedAmount():quote.expectedAmount().add(extra));
    }
    private BookingQuoteResponse estimate(Create input,CreateBookingRequest b) {
        return bookings.estimate(new com.jobhub.dto.job.BookingRequestsApi.Estimate(input.marketId(),
                new CreateBookingRequest(b.serviceTypeId(),b.optionId(),null,null,b.deliveryMode(),b.startDatetime(),
                        b.expectedEndDatetime(),b.requestedPickupTime(),b.pickup(),b.destination(),b.providerLocationId(),
                        b.meetingPoint(),b.customerNote(),b.answers(),b.paymentMethod(),b.pricingSelections()),
                input.searchLocation()));
    }
    private void requireSupported(ServiceOption option) {
        if(!Set.of("DIRECT_REQUEST","OPEN_REQUEST").contains(option.getProviderSelectionMode())
                || "ONE_CUSTOMER_MANY_PROVIDERS".equals(option.getFulfillmentModel())
                || option.getRequiredProviderCount()!=null && option.getRequiredProviderCount()>1)
            throw new IllegalArgumentException("Request MVP supports single-provider fulfillment only");
        if(option.getAllowedPaymentMethods().stream().noneMatch(Set.of("CARD","WALLET")::contains) || !"ADMIN".equals(option.getPricingOwner()))
            throw new IllegalArgumentException("Request MVP requires CARD or WALLET enabled and ADMIN pricing");
    }
    private CreateBookingRequest selected(BookingRequest r,Long providerId,Long locationId) {
        var b=read(r.getPayloadJson(),Create.class).booking();
        return new CreateBookingRequest(b.serviceTypeId(),b.optionId(),providerId,null,b.deliveryMode(),b.startDatetime(),
                b.expectedEndDatetime(),b.requestedPickupTime(),b.pickup(),b.destination(),locationId,b.meetingPoint(),
                b.customerNote(),b.answers(),b.paymentMethod(),b.pricingSelections());
    }
    private void dispatch(BookingRequest r,BookingRequestPolicy p) {
        List<Candidate> candidates=readCandidates(r.getCandidatesJson());
        // Stored queue is bounded to the first 100 nearest candidate rows.
        if(offers.findAllByRequestIdOrderByOfferIdAsc(r.getRequestId()).stream().anyMatch(o -> "PENDING".equals(o.getStatus())))return;
        if(!p.isEnabled() || !Instant.now().isBefore(r.getExpiresAt())) {stop(r,"UNMATCHED");return;}
        int limit="DIRECT_REQUEST".equals(r.getSelectionMode())?1:Math.max(1,Math.min(100,p.getOfferGroupSize()));
        int sent=0;
        // The first round of an extension rings only the booking's own provider, for longer: they are at work.
        boolean sameProviderRound=r.getExtendsJobId()!=null && r.getRetryOfRequestId()==null;
        Instant deadline=Instant.now().plusSeconds(sameProviderRound?extensionRingSeconds:p.getOfferTimeoutSeconds());
        if(deadline.isAfter(r.getExpiresAt()))deadline=r.getExpiresAt();
        while(r.getNextCandidate()<candidates.size() && sent<limit) {
            if(!Instant.now().isBefore(deadline))break;
            var candidate=candidates.get(r.getNextCandidate());r.setNextCandidate(r.getNextCandidate()+1);
            // The queue was built at request time; skip anyone suspended or put on penalty hold since.
            if(PenaltyHold.blocksNewBookings(providers.findById(candidate.providerId()).map(sp -> sp.getStatus()).orElse(null)))continue;
            BookingQuoteResponse quote;
            try {
                quote=bookings.quote(r.getUserId(),selected(r,candidate.providerId(),candidate.providerLocationId()));
                if(!"LKR".equals(quote.currencyCode()) || quote.expectedAmount().signum()<=0)continue;
            } catch(IllegalArgumentException|ResourceNotFoundException|ConflictException|CustomerEligibilityException unavailable) {
                continue; // Separate quote transaction cannot poison this dispatch transaction.
            }
            if(!Instant.now().isBefore(deadline))break;
            // The customer's extra goes to the provider on top of the quote, with no platform fee.
            var extra=zero(r.getExtraAmount());
            var amount=quote.expectedAmount().add(extra);
            var earnings=net(quote.expectedAmount(),quote.platformFee(),quote.providerEarnings()).add(extra);
            var offer=new BookingOffer();offer.setRequestId(r.getRequestId());offer.setProviderId(candidate.providerId());
            offer.setProviderLocationId(candidate.providerLocationId());offer.setStatus("PENDING");offer.setExpiresAt(deadline);
            offer.setQuotedAmount(amount);offer.setCurrencyCode(quote.currencyCode());
            offer.setPlatformFeePercentage(quote.platformFeePercentage());offer.setPlatformFee(quote.platformFee());
            offer.setProviderEarnings(quote.providerEarnings()==null&&extra.signum()==0?null:earnings);offers.saveAndFlush(offer);
            if(sent==0) {
                r.setQuotedAmount(amount);r.setCurrencyCode(quote.currencyCode());
                r.setPlatformFeePercentage(quote.platformFeePercentage());r.setPlatformFee(quote.platformFee());
                r.setProviderEarnings(quote.providerEarnings()==null&&extra.signum()==0?null:earnings);
            }
            sent++;
            // The event carries the offer's own creation time, so every channel reports one offeredAt.
            Instant offeredAt=OfferTiming.offeredAt(offer,Instant.now());
            var b=read(r.getPayloadJson(),Create.class).booking();
            event(r,providers.findById(candidate.providerId()).orElseThrow().getUserId(),offer.getOfferId(),"BOOKING_OFFER",deadline,offeredAt,
                    OfferTiming.context(offeredAt,deadline,b.serviceTypeId(),b.optionId(),r.getMarketId()));
        }
        if(sent==0)stop(r,"UNMATCHED");
    }
    private java.math.BigDecimal offeredAmount(BookingOffer o,BookingRequest r){return o.getQuotedAmount()==null?r.getQuotedAmount():o.getQuotedAmount();}
    private String offeredCurrency(BookingOffer o,BookingRequest r){return o.getCurrencyCode()==null?r.getCurrencyCode():o.getCurrencyCode();}
    private java.math.BigDecimal offeredPercentage(BookingOffer o,BookingRequest r){return o.getQuotedAmount()==null?r.getPlatformFeePercentage():o.getPlatformFeePercentage();}
    private java.math.BigDecimal offeredFee(BookingOffer o,BookingRequest r){return o.getQuotedAmount()==null?r.getPlatformFee():o.getPlatformFee();}
    private java.math.BigDecimal offeredNet(BookingOffer o,BookingRequest r){return o.getQuotedAmount()==null?r.getProviderEarnings():o.getProviderEarnings();}

    /** Owned requests that still need the customer's attention or payment recovery. */
    public static final List<String> ACTIVE_STATUSES = List.of("MATCHING","AWAITING_CUSTOMER_CONFIRMATION",
            "PAYMENT_PENDING","PAYMENT_RECONCILIATION","PAYMENT_REVIEW");
    public static final int ACTIVE_MAX_LIMIT = 100, BATCH_MAX_IDS = 50;

    /** Read-only: no locks, no expiry ticks. The event cursor is read first so later changes appear as newer events. */
    @Transactional(readOnly = true)
    public ActivePage active(Long userId,String cursor,int limit) {
        if(limit<1||limit>ACTIVE_MAX_LIMIT) throw new IllegalArgumentException("limit must be between 1 and "+ACTIVE_MAX_LIMIT);
        long eventCursor=eventCursor(userId), after=decodeCursor(cursor);
        var rows=requests.findByUserIdAndStatusInAndRequestIdGreaterThanOrderByRequestIdAsc(userId,ACTIVE_STATUSES,after,
                org.springframework.data.domain.PageRequest.of(0,limit+1));
        boolean more=rows.size()>limit; var page=more?rows.subList(0,limit):rows;
        String next=more?java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(("r:"+page.get(page.size()-1).getRequestId()).getBytes(StandardCharsets.UTF_8)):null;
        return new ActivePage(page.stream().map(this::view).toList(),next,eventCursor,Instant.now());
    }
    /** Read-only readback of explicitly supplied ids. Foreign and unknown ids are reported identically in notFound. */
    @Transactional(readOnly = true)
    public Batch batch(Long userId,List<Long> ids) {
        if(ids==null||ids.isEmpty()) throw new IllegalArgumentException("ids is required");
        var wanted=new java.util.LinkedHashSet<Long>();
        for(Long id:ids){ if(id==null||id<1) throw new IllegalArgumentException("ids must be positive"); wanted.add(id); }
        if(wanted.size()>BATCH_MAX_IDS) throw new IllegalArgumentException("At most "+BATCH_MAX_IDS+" ids per request");
        long eventCursor=eventCursor(userId);
        var found=new java.util.HashMap<Long,BookingRequest>();
        requests.findAllByUserIdAndRequestIdIn(userId,wanted).forEach(r -> found.put(r.getRequestId(),r));
        var items=new java.util.ArrayList<View>(); var missing=new java.util.ArrayList<Long>();
        for(Long id:wanted){ var r=found.get(id); if(r==null) missing.add(id); else items.add(view(r)); }
        return new Batch(items,missing,eventCursor,Instant.now());
    }
    private long eventCursor(Long userId){return events.findTopByUserIdOrderByEventIdDesc(userId).map(BookingDispatchEvent::getEventId).orElse(0L);}
    private static long decodeCursor(String cursor) {
        if(cursor==null||cursor.isBlank()) return 0L;
        try{
            String v=new String(java.util.Base64.getUrlDecoder().decode(cursor.trim()),StandardCharsets.UTF_8);
            if(!v.startsWith("r:")) throw new IllegalArgumentException();
            long id=Long.parseLong(v.substring(2)); if(id<0) throw new IllegalArgumentException(); return id;
        }catch(IllegalArgumentException e){throw new IllegalArgumentException("Invalid cursor");}
    }

    @Transactional
    public View get(Long userId,Long id) { var r=owned(userId,id); tick(r); return view(r); }
    @Transactional
    public List<Offer> providerOffers(Long userId) {return providerOffers(userId,null);}
    /**
     * Live offers for this provider. scheduledDate (YYYY-MM-DD, optional) keeps only offers whose market-local
     * requested start (pickup time for a ride) falls on that date.
     */
    @Transactional
    public List<Offer> providerOffers(Long userId,String scheduledDate) {
        var date=BookingSummaryFields.scheduledDate(scheduledDate);
        Long providerId=providerId(userId);
        record Live(BookingOffer offer,BookingRequest request,CreateBookingRequest booking) {}
        var live=new ArrayList<Live>();
        for(var offer:offers.findAllByProviderIdAndStatusOrderByOfferIdAsc(providerId,"PENDING")) {
            var r=locked(offer.getRequestId()); tick(r);
            if(!"MATCHING".equals(r.getStatus()) || !"PENDING".equals(offer.getStatus()) || !Instant.now().isBefore(offer.getExpiresAt())) continue;
            var b=read(r.getPayloadJson(),Create.class).booking();
            if(date!=null && !BookingSummaryFields.startsOn(b.startDatetime()!=null?b.startDatetime():b.requestedPickupTime(),date)) continue;
            live.add(new Live(offer,r,b));
        }
        var hospitalFieldIds=hospitalFieldIds(live.stream().map(Live::booking).toList());
        var result=new ArrayList<Offer>();
        var marketLookup=MarketTime.cached(id -> markets.findById(id));
        Instant serverTime=Instant.now();
        for(var l:live) {
            var offer=l.offer(); var r=l.request(); var b=l.booking();
            Instant offeredAt=OfferTiming.offeredAt(offer,null);
            var market=MarketTime.of(r.getMarketId(),b.startDatetime(),b.expectedEndDatetime(),marketLookup);
            var pickup=MarketTime.of(r.getMarketId(),b.requestedPickupTime(),null,marketLookup).startUtc();
            result.add(new Offer(offer.getOfferId(),r.getRequestId(),offer.getStatus(),offer.getExpiresAt(),b.serviceTypeId(),b.optionId(),
                    b.deliveryMode(),b.startDatetime(),b.expectedEndDatetime(),b.requestedPickupTime(),offer.getProviderLocationId(),offeredAmount(offer,r),offeredCurrency(offer,r),
                    b.pickup(),b.destination(),b.meetingPoint(),offeredPercentage(offer,r),offeredFee(offer,r),offeredNet(offer,r),
                    market.marketId(),market.marketTimezone(),market.startUtc(),market.endUtc(),pickup,
                    hospitalName(b,hospitalFieldIds),r.getExtendsJobId(),offeredAt,OfferTiming.responseWindowSeconds(offeredAt,offer.getExpiresAt()),serverTime));
        }
        return result;
    }
    /** Answered field ids that are CG_HOSPITAL_NAME, resolved with one query for all listed offers. */
    private Set<Long> hospitalFieldIds(List<CreateBookingRequest> bookings) {
        var answered=new HashSet<Long>();
        for(var b:bookings) if(b.answers()!=null) b.answers().forEach(a -> {if(a!=null && a.fieldId()!=null) answered.add(a.fieldId());});
        if(answered.isEmpty()) return Set.of();
        var ids=new HashSet<Long>();
        customFields.findAllByFieldIdIn(answered).forEach(f -> {
            if(BookingSummaryFields.HOSPITAL_NAME_FIELD.equalsIgnoreCase(f.getCode())) ids.add(f.getFieldId());
        });
        return ids;
    }
    private static String hospitalName(CreateBookingRequest b,Set<Long> hospitalFieldIds) {
        if(b.answers()==null || hospitalFieldIds.isEmpty()) return null;
        for(var a:b.answers()) {
            if(a!=null && hospitalFieldIds.contains(a.fieldId())) {
                var name=BookingSummaryFields.hospitalName(a.value());
                if(name!=null) return name;
            }
        }
        return null;
    }
    @Transactional
    public View accept(Long userId,Long offerId) {
        var initial=offers.findById(offerId).orElseThrow(() -> new ResourceNotFoundException("Offer not found"));
        Long providerId=providerId(userId);
        if(!providerId.equals(initial.getProviderId())) throw new ResourceNotFoundException("Offer not found");
        String providerStatus=providers.findById(providerId).map(p -> p.getStatus()).orElse(null);
        if("SUSPENDED".equals(providerStatus))
            throw new ConflictException("Your provider account is suspended; contact support");
        if(PenaltyHold.STATUS.equals(providerStatus))
            throw new ConflictException("You have unpaid penalties. Top up your wallet to pay them in full before taking new bookings","PENALTY_PAYMENT_HOLD");
        var r=locked(initial.getRequestId());
        var offer=offers.findById(offerId).orElseThrow();
        if(r.getJobId()!=null && !"MATCHING".equals(r.getStatus())) {
            // A locking read sees the winning transaction's new job even under MySQL REPEATABLE READ.
            var existingJob=jobs.lockPaymentJob(r.getJobId()).orElseThrow();
            if(providerId.equals(existingJob.getAssignedServiceProviderId()) && !"CANCELLED".equals(r.getStatus()))return view(r);
            throw new ConflictException("Already accepted by another provider");
        }
        if("ACCEPTED".equals(offer.getStatus()) && r.getJobId()!=null) return view(r);
        if(!"MATCHING".equals(r.getStatus()) || !"PENDING".equals(offer.getStatus())
                || !Instant.now().isBefore(offer.getExpiresAt()) || !Instant.now().isBefore(r.getExpiresAt()))
            throw new ConflictException("CANCELLED".equals(offer.getStatus()) && r.getJobId()!=null
                    ?"Already accepted by another provider":"Offer is no longer available");
        var policy=policies.findById(r.getOptionId()).filter(BookingRequestPolicy::isEnabled)
                .orElseThrow(() -> new ConflictException("Booking requests disabled for this option"));
        var job=bookings.reserveRequestBooking(r.getUserId(),selected(r,providerId,offer.getProviderLocationId()));
        addExtra(job,r.getExtraAmount());
        if(offeredAmount(offer,r)==null || offeredAmount(offer,r).compareTo(job.getExpectedAmount())!=0
                || !Objects.equals(offeredCurrency(offer,r),job.getCurrencyCode())
                || zero(offeredPercentage(offer,r)).compareTo(zero(job.getPlatformFeePercentage()))!=0
                || zero(offeredFee(offer,r)).compareTo(zero(job.getPlatformFee()))!=0
                || net(offeredAmount(offer,r),offeredFee(offer,r),offeredNet(offer,r)).compareTo(
                        net(job.getExpectedAmount(),job.getPlatformFee(),job.getProviderEarnings()))!=0)
            throw new ConflictException("The offered price or platform fee changed; cancel this request and request a new quote");
        var providerMarket=job.getMarketId();
        if(!r.getMarketId().equals(providerMarket)) throw new ConflictException("Provider market changed; search again");
        startNoEarlierThanAcceptance(job);
        r.setJobId(job.getJobId()); r.setQuotedAmount(job.getExpectedAmount()); r.setCurrencyCode(job.getCurrencyCode());
        r.setPlatformFeePercentage(zero(job.getPlatformFeePercentage()));r.setPlatformFee(zero(job.getPlatformFee()));
        r.setProviderEarnings(net(job.getExpectedAmount(),job.getPlatformFee(),job.getProviderEarnings()));
        if(!"LKR".equals(job.getCurrencyCode())) throw new IllegalArgumentException("Only LKR is supported");
        offer.setStatus("ACCEPTED");
        for(var other:offers.findAllByRequestIdOrderByOfferIdAsc(r.getRequestId())) {
            if(!other.getOfferId().equals(offerId) && "PENDING".equals(other.getStatus())) {
                other.setStatus("CANCELLED");
                event(r,providers.findById(other.getProviderId()).orElseThrow().getUserId(),other.getOfferId(),"OFFER_CANCELLED",null);
            }
        }
        r.setStatus("AWAITING_CUSTOMER_CONFIRMATION");
        r.setConfirmationExpiresAt(Instant.now().plusSeconds(policy.getConfirmationTimeoutSeconds()));
        r.setPaymentDeadlineLimit(r.getConfirmationExpiresAt().plus(Duration.ofMinutes(providerExtensionMinutes)));
        event(r,r.getUserId(),offerId,"PROVIDER_ACCEPTED",r.getConfirmationExpiresAt());
        event(r,userId,offerId,"OFFER_ACCEPTED",null);
        return view(r);
    }
    /** Adds the customer's extra to a freshly priced booking: to the price and the provider's earnings, not the fee. */
    private void addExtra(Job job,java.math.BigDecimal extra) {
        if(extra==null || extra.signum()==0) return;
        job.setProviderEarnings(net(job.getExpectedAmount(),job.getPlatformFee(),job.getProviderEarnings()).add(extra));
        job.setExpectedAmount(job.getExpectedAmount().add(extra));
        if(job.getTotalAmount()!=null) job.setTotalAmount(job.getTotalAmount().add(extra));
        job.setExtraAmount(extra);
        jobs.save(job);
    }
    /**
     * "Now" requests (options with 0 notice) carry a start that has already passed when a provider accepts.
     * The service clock starts at acceptance, keeping the booked duration.
     */
    void startNoEarlierThanAcceptance(Job job) {
        if(job.getStartDatetime()==null) return;
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        LocalDateTime now=LocalDateTime.now(zone).withNano(0);
        if(!job.getStartDatetime().isBefore(now)) return;
        Duration length=job.getExpectedEndDatetime()==null?Duration.ZERO:Duration.between(job.getStartDatetime(),job.getExpectedEndDatetime());
        job.setStartDatetime(now);
        if(job.getExpectedEndDatetime()!=null) job.setExpectedEndDatetime(now.plus(length));
    }
    @Transactional(readOnly=true)
    public BookingResponse providerBooking(Long userId,Long jobId) {
        var request=requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        var job=jobs.findById(request.getJobId()).orElseThrow();
        // Read-only: the assigned provider or an active team member (removed/declined/cancelled members get 404).
        // START, completion and payment actions keep their own assigned-provider checks.
        if(!jobs.providerCanView(jobId,providerId(userId),RatingService.INACTIVE_ASSIGNMENTS)) throw new ResourceNotFoundException("Booking not found");
        return bookings.dispatchResponse(job);
    }
    @Transactional
    public View decline(Long userId,Long offerId) {
        var initial=offers.findById(offerId).orElseThrow(() -> new ResourceNotFoundException("Offer not found"));
        if(!providerId(userId).equals(initial.getProviderId())) throw new ResourceNotFoundException("Offer not found");
        var r=locked(initial.getRequestId()); var offer=offers.findById(offerId).orElseThrow();
        if("DECLINED".equals(offer.getStatus())) return view(r);
        if(!"MATCHING".equals(r.getStatus()) || !"PENDING".equals(offer.getStatus())) throw new ConflictException("Offer no longer pending");
        offer.setStatus("DECLINED");event(r,userId,offerId,"OFFER_DECLINED",null);
        tick(r); return view(r);
    }
    @Transactional
    public Checkout confirm(Long userId,Long id,Confirm contact) {
        var r=owned(userId,id);
        if(paymentGateway.isMock())throw new ConflictException("Use confirm-mock-card with a saved mock methodId");
        if(!"CARD".equals(requestMethod(r)))throw new ConflictException("Use confirm-wallet for a WALLET request");
        if("PAYMENT_PENDING".equals(r.getStatus())) {
            if(!contact.cardMethod().equals(r.getCheckoutMethod())) throw new ConflictException("Checkout already started with another card method");
            return read(r.getCheckoutJson(),Checkout.class);
        }
        if(!"AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) || !Instant.now().isBefore(r.getConfirmationExpiresAt()))
            throw new ConflictException("Customer confirmation expired or provider has not accepted");
        var job=payableJob(r);
        r.setPaymentOrderId("BR-"+UUID.randomUUID()); r.setCheckoutMethod(contact.cardMethod());
        boolean useGenie=genieSelected();
        String saveTo=useGenie && genieCards!=null && Boolean.TRUE.equals(contact.saveCard())?genieCards.customerFor(userId):null;
        var session=useGenie?genie.checkout(r,job,saveTo,saveTo!=null):checkout.checkout(r,job,contact);
        job.setPaymentStatus("PENDING");
        r.setPaymentFundingMode(useGenie?genie.fundingMode():checkout.fundingMode());
        r.setCheckoutJson(write(session)); r.setStatus("PAYMENT_PENDING"); r.setPaymentStatus("PENDING"); r.setPaymentStartedAt(Instant.now());
        return session;
    }
    private Job payableJob(BookingRequest r) {
        if(!"AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) || !Instant.now().isBefore(r.getConfirmationExpiresAt()))
            throw new ConflictException("Customer confirmation expired or provider has not accepted");
        var job=jobs.lockPaymentJob(r.getJobId()).orElseThrow();
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        if(!job.getStartDatetime().atZone(zone).toInstant().isAfter(Instant.now())) throw new ConflictException("Booking start time has passed");
        return job;
    }
    /**
     * Pays with a card saved at Genie: no card form. The returned launchMode is NONE when Genie charged (or tried to
     * charge) the card directly, or REDIRECT when the bank wants the customer on the Genie page (for example OTP).
     * The order is kept even if the charge call fails, so a charge that did go through is never lost.
     */
    @Transactional
    public Checkout confirmSavedCard(Long userId,Long id,String cardId,String payerIp) {
        if(!genieSelected() || genieCards==null) throw new PaymentUnavailableException("Saved cards need the Genie card gateway");
        var r=owned(userId,id);
        if(!"CARD".equals(requestMethod(r)))throw new ConflictException("Use confirm-wallet for a WALLET request");
        if("PAYMENT_PENDING".equals(r.getStatus())) return read(r.getCheckoutJson(),Checkout.class);
        if(r.getConfirmationExpiresAt()==null) throw new ConflictException("Customer confirmation expired or provider has not accepted");
        var job=payableJob(r);
        String customer=genieCards.ownerOf(userId,cardId);
        r.setPaymentOrderId("BR-"+UUID.randomUUID()); r.setCheckoutMethod("SAVED_CARD");
        var charge=genie.chargeSavedCard(r,job,customer,cardId,payerIp);
        job.setPaymentStatus("PENDING"); r.setPaymentFundingMode(genie.fundingMode());
        r.setStatus("PAYMENT_PENDING"); r.setPaymentStatus("PENDING"); r.setPaymentStartedAt(Instant.now());
        var tx=charge.charged();
        String code=tx==null?null:GenieBookingCheckout.statusCode(tx.state());
        var transaction=Map.of("transactionId",charge.transactionId());
        var session="0".equals(code) && tx.url()!=null
                ?new Checkout(tx.url(),transaction,"PAYMENT_PENDING",GenieBookingCheckout.PROVIDER,Checkout.REDIRECT,genie.returnUrl())
                :new Checkout(null,transaction,"PAYMENT_PENDING",GenieBookingCheckout.PROVIDER,Checkout.NONE,null);
        r.setCheckoutJson(write(session));
        if(code!=null && !"0".equals(code)) {
            try { genieNotification(charge.transactionId()); }
            catch(RuntimeException e) {
                // Keep the order: the webhook, a refresh or reconciliation settles it. Rolling back could lose a charge.
                org.slf4j.LoggerFactory.getLogger(BookingRequestService.class)
                        .warn("Saved-card outcome for request {} not applied yet: {}",r.getRequestId(),e.getMessage());
            }
        }
        return new Checkout(session.actionUrl(),session.fields(),r.getStatus(),session.provider(),session.launchMode(),session.returnUrl());
    }
    /** Explicit synthetic success only; never calls a merchant or debits a wallet. */
    @Transactional
    public View confirmMockCard(Long userId,Long id,Long methodId) {
        if(!paymentGateway.isMock())throw new PaymentUnavailableException("Mock booking card payments are disabled");
        paymentGateway.requireEnabled();
        var r=owned(userId,id);
        if(!"CARD".equals(requestMethod(r)) || r.getJobId()==null)
            throw new ConflictException("Provider must accept a CARD request first");
        var job=jobs.lockPaymentJob(r.getJobId()).orElseThrow();
        // Serialize saved-method use with removal. Replay uses the frozen proof,
        // including when the method has since been removed.
        users.lockById(userId).filter(u -> "ACTIVE".equals(u.getStatus()))
                .orElseThrow(() -> new ConflictException("Inactive account"));
        String proof="MOCK-BR-"+id+"-METHOD-"+methodId;
        if("MOCK".equals(r.getPaymentFundingMode()) && "PAID".equals(r.getPaymentStatus())) {
            if(!proof.equals(r.getGatewayPaymentId()))throw new ConflictException("Booking already paid with another mock method");
            return view(r);
        }
        if(!"AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) || r.getConfirmationExpiresAt()==null
                || !Instant.now().isBefore(r.getConfirmationExpiresAt()) || !"AWAITING_PAYMENT".equals(job.getJobStatus())
                || !"CARD".equals(job.getPaymentMethod()) || !"PENDING".equals(job.getPaymentStatus()))
            throw new ConflictException("Customer confirmation expired or provider has not accepted");
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        if(!job.getStartDatetime().atZone(zone).toInstant().isAfter(Instant.now()))throw new ConflictException("Booking start time has passed");
        if(!"LKR".equals(job.getCurrencyCode()) || job.getExpectedAmount()==null || job.getExpectedAmount().signum()<=0
                || !Objects.equals(job.getCurrencyCode(),r.getCurrencyCode()) || r.getQuotedAmount()==null
                || job.getExpectedAmount().compareTo(r.getQuotedAmount())!=0)
            throw new ConflictException("Saved booking payment amount or currency is invalid");
        var card=instruments.findById(methodId).filter(m -> userId.equals(m.getUserId()) && "MOCK".equals(m.getProvider())
                && "CARD".equals(m.getType()) && "VERIFIED_MOCK".equals(m.getStatus()))
                .orElseThrow(() -> new ResourceNotFoundException("Verified mock card not found"));
        var notice=new BookingPaymentNotice();notice.setRequestId(id);notice.setPaymentId(proof);
        notice.setStatusCode("2");notice.setReceivedAt(Instant.now());notices.saveAndFlush(notice);
        r.setGatewayPaymentId(proof);r.setPaymentFundingMode("MOCK");r.setPaymentStartedAt(Instant.now());
        r.setCheckoutMethod(card.getBrand()==null?"VISA":card.getBrand());
        r.setPaymentStatus("PAID");job.setPaymentStatus("PAID");
        confirmService(r,job);
        audit.record(userId,"MOCK_CARD_BOOKING_CONFIRMED","BOOKING_REQUEST",id,null,Map.of("methodId",methodId,"fundingMode","MOCK"));
        return view(r);
    }
    /** Reserve existing wallet funds only after provider acceptance and explicit customer confirmation. */
    @Transactional(noRollbackFor=InsufficientWalletFundsException.class)
    public View confirmWallet(Long userId,Long id) {
        var r=owned(userId,id);
        if(!"WALLET".equals(requestMethod(r)) || r.getJobId()==null)throw new ConflictException("Provider must accept a WALLET request first");
        var job=jobs.lockPaymentJob(r.getJobId()).orElseThrow();
        if(!"WALLET".equals(job.getPaymentMethod()))
            throw new ConflictException("This request does not use WALLET");
        if(Set.of("CONFIRMED","NO_SHOW_REVIEW","IN_PROGRESS","AWAITING_COMPLETION_CONFIRMATION","COMPLETED").contains(r.getStatus())
                && Set.of("RESERVED","SETTLED").contains(r.getPaymentStatus()))return view(r);
        if(!"AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) || r.getConfirmationExpiresAt()==null
                || !Instant.now().isBefore(r.getConfirmationExpiresAt()))
            throw new ConflictException("Customer confirmation expired or provider has not accepted");
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        if(!job.getStartDatetime().atZone(zone).toInstant().isAfter(Instant.now()))throw new ConflictException("Booking start time has passed");
        com.jobhub.dto.customer.WalletApi.Operation reservation;
        try { reservation=wallets.reserveRequestBooking(userId,job.getJobId()); }
        catch(InsufficientWalletFundsException e) {
            // A failed attempt inside the window: keep the job and grant the one-time retry window (committed via noRollbackFor).
            r.setPaymentStatus("FAILED");
            if(startRetryWindow(r,job)) paymentFailedEvents(r,job);
            throw e;
        }
        r.setPaymentFundingMode(reservation.fundingMode());r.setPaymentStatus("RESERVED");r.setPaymentStartedAt(Instant.now());
        confirmService(r,job);return view(r);
    }
    /** Change CARD/WALLET on an accepted request before a card checkout can be in flight. */
    @Transactional
    public View changePaymentMethod(Long userId,Long id,String targetMethod) {
        var r=owned(userId,id);
        if(!Set.of("CARD","WALLET").contains(targetMethod))
            throw new IllegalArgumentException("Payment method must be CARD or WALLET");
        var currentMethod=requestMethod(r);
        if(currentMethod.equals(targetMethod))return view(r);
        var job=jobs.lockPaymentJob(r.getJobId()).orElseThrow(() -> new ResourceNotFoundException("Accepted booking not found"));
        if(!"AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) || r.getConfirmationExpiresAt()==null
                || !Instant.now().isBefore(r.getConfirmationExpiresAt()) || !"AWAITING_PAYMENT".equals(job.getJobStatus()))
            throw new ConflictException("Payment method can only be changed on an accepted, unpaid request");
        boolean untouched="NOT_STARTED".equals(r.getPaymentStatus()) && r.getPaymentOrderId()==null;
        boolean failedWallet="WALLET".equals(currentMethod) && "FAILED".equals(r.getPaymentStatus())
                && r.getPaymentOrderId()==null;
        if(!untouched && !failedWallet)
            throw new ConflictException("Payment method cannot be changed after a card checkout starts or payment is funded");
        var option=options.findLockedById(r.getOptionId()).orElseThrow(() -> new ResourceNotFoundException("Option not found"));
        if(!option.getAllowedPaymentMethods().contains(targetMethod))
            throw new ConflictException("The selected payment method is not allowed for this service");
        if("CARD".equals(targetMethod))requireCardReady();
        var oldRequest=read(r.getPayloadJson(),Create.class);
        var oldBooking=oldRequest.booking();
        var updatedBooking=new CreateBookingRequest(oldBooking.serviceTypeId(),oldBooking.optionId(),oldBooking.providerId(),
                oldBooking.providerIds(),oldBooking.deliveryMode(),oldBooking.startDatetime(),oldBooking.expectedEndDatetime(),
                oldBooking.requestedPickupTime(),oldBooking.pickup(),oldBooking.destination(),oldBooking.providerLocationId(),
                oldBooking.meetingPoint(),oldBooking.customerNote(),oldBooking.answers(),targetMethod,oldBooking.pricingSelections());
        r.setPayloadJson(write(new Create(oldRequest.marketId(),updatedBooking,oldRequest.searchLocation(),oldRequest.radiusKm(),
                oldRequest.languages(),oldRequest.requiredSkillIds(),oldRequest.providerFilters())));
        job.setPaymentMethod(targetMethod);
        job.setPaymentStatus("PENDING");
        r.setPaymentStatus("NOT_STARTED");
        event(r,r.getUserId(),null,"PAYMENT_METHOD_CHANGED",null);
        event(r,providers.findById(job.getAssignedServiceProviderId()).orElseThrow().getUserId(),null,"PAYMENT_METHOD_CHANGED",null);
        audit.record(userId,"BOOKING_PAYMENT_METHOD_CHANGED","BOOKING_REQUEST",id,Map.of("paymentMethod",currentMethod),Map.of("paymentMethod",targetMethod));
        return view(r);
    }
    private String requestMethod(BookingRequest r) {return read(r.getPayloadJson(),Create.class).booking().paymentMethod();}
    private BookingRequest providerOwnedRequest(Long userId,Long id) {
        var r=locked(id);
        if(r.getJobId()==null)throw new ResourceNotFoundException("Accepted booking request not found");
        var job=jobs.lockPaymentJob(r.getJobId()).orElseThrow(() -> new ResourceNotFoundException("Booking not found"));
        if(!providerId(userId).equals(job.getAssignedServiceProviderId()))throw new ResourceNotFoundException("Booking request not found");
        return r;
    }
    private boolean unpaidWindow(BookingRequest r) {
        return "AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) && r.getConfirmationExpiresAt()!=null
                && Instant.now().isBefore(r.getConfirmationExpiresAt())
                && Set.of("NOT_STARTED","FAILED").contains(r.getPaymentStatus());
    }
    @Transactional
    public PaymentWindow paymentWindow(Long userId,Long id,boolean provider) {
        var r=provider?providerOwnedRequest(userId,id):owned(userId,id);tick(r);
        boolean unpaid=unpaidWindow(r);
        return new PaymentWindow(id,r.getStatus(),r.getPaymentStatus(),r.getConfirmationExpiresAt(),r.getPaymentDeadlineLimit(),
                r.getPaymentRetryStartedAt(),
                !provider && unpaid,PENDING_PAYMENT.contains(r.getStatus())
                        || (provider?unpaid:Set.of("MATCHING","AWAITING_CUSTOMER_CONFIRMATION","UNMATCHED","EXPIRED","CANCELLED").contains(r.getStatus())),
                provider && unpaid && r.getPaymentDeadlineLimit()!=null && r.getConfirmationExpiresAt().isBefore(r.getPaymentDeadlineLimit()),
                r.getOutcomeReason(),r.getPaymentStartedAt(),paymentReviewAt(r));
    }
    @Transactional
    public View providerCancel(Long userId,Long id) {
        var r=providerOwnedRequest(userId,id);
        if("CANCELLED".equals(r.getStatus()))return view(r);
        if(PENDING_PAYMENT.contains(r.getStatus())) {
            r=cancelPendingPayment(r,"PROVIDER_CANCELLED");
            audit.record(userId,"PROVIDER_CANCELLED_PENDING_PAYMENT","BOOKING_REQUEST",id,null,view(r));return view(r);
        }
        if(!unpaidWindow(r))throw new ConflictException("Only an accepted unpaid request can be cancelled; paid bookings use the booking cancellation");
        r.setOutcomeReason("PROVIDER_CANCELLED");
        stop(r,"CANCELLED");audit.record(userId,"PROVIDER_CANCELLED_UNPAID_REQUEST","BOOKING_REQUEST",id,null,view(r));return view(r);
    }
    private static final Set<String> PENDING_PAYMENT=Set.of("PAYMENT_PENDING","PAYMENT_RECONCILIATION");
    /**
     * Cancels a booking whose checkout never completed. Genie is asked for the current outcome first, so a
     * payment that already succeeded is confirmed instead of cancelled. A success arriving later (PayHere, or
     * a Genie page still open) lands on a stopped request and goes to refund review in applyNotice.
     */
    private BookingRequest cancelPendingPayment(BookingRequest r,String reason) {return cancelPendingPayment(r,reason,"BOOKING_CANCELLED",false);}
    /** automatic: the 15-minute timer; it never throws, and leaves the booking for the next scan when Genie can't be read. */
    private BookingRequest cancelPendingPayment(BookingRequest r,String reason,String customerEvent,boolean automatic) {
        if(genie!=null && r.getPaymentFundingMode()!=null && r.getPaymentFundingMode().startsWith("GENIE") && r.getCheckoutJson()!=null) {
            var session=read(r.getCheckoutJson(),Checkout.class);
            String transactionId=session.fields()==null?null:session.fields().get("transactionId");
            if(transactionId!=null) {
                if(!automatic) genieNotification(transactionId);
                else try{genieNotification(transactionId);}catch(RuntimeException e){
                    org.slf4j.LoggerFactory.getLogger(BookingRequestService.class).warn("Booking request {} payment timeout deferred: Genie unavailable ({})",r.getRequestId(),e.getClass().getSimpleName());
                    return r;
                }
            }
            r=locked(r.getRequestId());
        }
        if(notices.existsByRequestIdAndStatusCode(r.getRequestId(),"2") || !PENDING_PAYMENT.contains(r.getStatus())) {
            if(automatic || "CANCELLED".equals(r.getStatus())) return r;
            throw new ConflictException("The payment has already completed; cancel the booking from the booking page instead");
        }
        r.setPaymentStatus("CANCELLED");
        if(r.getJobId()!=null) jobs.lockPaymentJob(r.getJobId()).ifPresent(j -> j.setPaymentStatus("CANCELLED"));
        r.setOutcomeReason(reason);
        stop(r,"CANCELLED",customerEvent);
        return r;
    }
    @Transactional
    public View extendPaymentDeadline(Long userId,Long id,Instant deadline) {
        var r=providerOwnedRequest(userId,id);
        if(!unpaidWindow(r))throw new ConflictException("Only an unexpired unpaid confirmation window can be extended");
        if(deadline.equals(r.getConfirmationExpiresAt()))return view(r);
        var job=jobs.findById(r.getJobId()).orElseThrow();
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        if(r.getPaymentDeadlineLimit()==null || !deadline.isAfter(r.getConfirmationExpiresAt())
                || deadline.isAfter(r.getPaymentDeadlineLimit()) || !deadline.isBefore(job.getStartDatetime().atZone(zone).toInstant()))
            throw new IllegalArgumentException("Deadline must extend the current window, stay within its extension limit and precede service start");
        var previous=r.getConfirmationExpiresAt();r.setConfirmationExpiresAt(deadline);
        event(r,r.getUserId(),null,"PAYMENT_DEADLINE_EXTENDED",deadline);event(r,userId,null,"PAYMENT_DEADLINE_EXTENDED",deadline);
        audit.record(userId,"PAYMENT_DEADLINE_EXTENDED","BOOKING_REQUEST",id,Map.of("deadline",previous),Map.of("deadline",deadline));
        return view(r);
    }
    /**
     * Opens the single retry window after the first failed payment attempt: deadline becomes
     * max(current deadline, now + the retry window), capped at service start. Returns false if it was already opened.
     */
    private boolean startRetryWindow(BookingRequest r,Job job) {
        if(r.getPaymentRetryStartedAt()!=null) return false;
        var now=Instant.now();
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        var serviceStart=job.getStartDatetime().atZone(zone).toInstant();
        var deadline=now.plus(Duration.ofMinutes(paymentRetryMinutes));
        if(deadline.isAfter(serviceStart)) deadline=serviceStart;
        r.setPaymentRetryStartedAt(now);
        if(r.getConfirmationExpiresAt()==null || deadline.isAfter(r.getConfirmationExpiresAt())) r.setConfirmationExpiresAt(deadline);
        if(r.getPaymentDeadlineLimit()==null || r.getConfirmationExpiresAt().isAfter(r.getPaymentDeadlineLimit()))
            r.setPaymentDeadlineLimit(r.getConfirmationExpiresAt());
        return true;
    }
    private void paymentFailedEvents(BookingRequest r,Job job) {
        event(r,r.getUserId(),null,"PAYMENT_FAILED",r.getConfirmationExpiresAt());
        event(r,providers.findById(job.getAssignedServiceProviderId()).orElseThrow().getUserId(),null,"PAYMENT_FAILED",r.getConfirmationExpiresAt());
    }
    private boolean paymentReady(Job job) {
        return "CARD".equals(job.getPaymentMethod()) && "PAID".equals(job.getPaymentStatus())
            || "WALLET".equals(job.getPaymentMethod()) && "RESERVED".equals(job.getPaymentStatus());
    }
    private void settleRequest(Long userId,Job job) {
        if("WALLET".equals(job.getPaymentMethod()))wallets.settleRequestWalletBooking(userId,job.getJobId());
        else if("CARD".equals(job.getPaymentMethod()))wallets.settleCardBooking(userId,job.getJobId());
        else throw new ConflictException("Unsupported booking payment method");
    }
    private void confirmService(BookingRequest r,Job job) {
        r.setStatus("CONFIRMED");job.setJobStatus("CONFIRMED");r.setStartCode(codes.encrypt(codes.generate()));
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        r.setCodeExpiresAt(job.getExpectedEndDatetime().atZone(zone).toInstant().plus(Duration.ofHours(24)));
        r.setRefundPolicyId(currentRefundPolicyId(job));
        event(r,r.getUserId(),null,"BOOKING_CONFIRMED",null);
        Long providerUserId=providers.findById(job.getAssignedServiceProviderId()).orElseThrow().getUserId();
        event(r,providerUserId,null,"BOOKING_CONFIRMED",null);
        // SMS to both after commit (BookingConfirmationSms); confirmService runs once per booking, on the CONFIRMED transition.
        if(publisher!=null)publisher.publishEvent(new BookingConfirmationSms.Confirmed(job.getJobId(),r.getUserId(),providerUserId));
        tracking.onConfirmed(job);
    }
    @Transactional
    public View cancel(Long userId,Long id) {
        var r=owned(userId,id);
        if("CANCELLED".equals(r.getStatus())) return view(r);
        if(PENDING_PAYMENT.contains(r.getStatus())) return view(cancelPendingPayment(r,"CUSTOMER_CANCELLED"));
        if(!Set.of("MATCHING","AWAITING_CUSTOMER_CONFIRMATION","UNMATCHED","EXPIRED").contains(r.getStatus()))
            throw new ConflictException("Payment or confirmed booking requires reconciliation/refund; cancellation is not available here");
        if(r.getOutcomeReason()==null) r.setOutcomeReason("CUSTOMER_CANCELLED");
        stop(r,"CANCELLED"); return view(r);
    }
    /**
     * A verified gateway outcome. statusCode uses the PayHere codes for every gateway: 2 paid, 0 pending,
     * -1 cancelled, -2 failed, -3 reversed or charged back. acceptedMethod false sends a payment to review.
     */
    record GatewayNotice(String gateway,String orderId,String paymentId,BigDecimal amount,String currency,
                         String statusCode,boolean acceptedMethod) {}
    @Transactional
    public void notification(Map<String,String> params) {
        checkout.verify(params);
        applyNotice(new GatewayNotice("PAYHERE",params.get("order_id"),params.get("payment_id"),
                new BigDecimal(params.get("payhere_amount")),params.get("payhere_currency"),params.get("status_code"),
                Set.of("VISA","MASTER").contains(params.get("method"))));
    }
    /**
     * Genie webhook or customer refresh: the transaction is read from Genie with our API key, so its state,
     * amount and order id come from Genie itself. Refund and unrelated merchant transactions are ignored.
     */
    @Transactional
    public void genieNotification(String transactionId) {
        if(genie==null) throw new PaymentUnavailableException("Genie verification is not configured");
        var tx=genie.fetch(transactionId);
        String code=GenieBookingCheckout.statusCode(tx.state());
        if(code==null || tx.localId()==null || !tx.localId().startsWith("BR-")) return;
        // Genie offers cards, QR and wallets on its page; every confirmed method is real money.
        applyNotice(new GatewayNotice(GenieBookingCheckout.PROVIDER,tx.localId(),tx.id(),tx.amountDecimal(),tx.currency(),code,true));
    }
    /** Customer came back from the Genie page: read the current outcome instead of waiting for the webhook. */
    @Transactional
    public View refreshPayment(Long userId,Long id) {
        var r=requests.findById(id).filter(x -> userId.equals(x.getUserId()))
                .orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(genie!=null && r.getPaymentFundingMode()!=null && r.getPaymentFundingMode().startsWith("GENIE")
                && Set.of("PAYMENT_PENDING","PAYMENT_RECONCILIATION").contains(r.getStatus()) && r.getCheckoutJson()!=null) {
            var session=read(r.getCheckoutJson(),Checkout.class);
            String transactionId=session.fields()==null?null:session.fields().get("transactionId");
            if(transactionId!=null) genieNotification(transactionId);
        }
        return view(owned(userId,id));
    }
    private static final Set<String> UNPAID_ACTIVE=Set.of("PAYMENT_PENDING","PAYMENT_RECONCILIATION","AWAITING_CUSTOMER_CONFIRMATION");
    /**
     * Genie or PayHere took the money, but the booking can't use it: it was already cancelled or expired, the start
     * time passed, the order was an older checkout, or the card type isn't accepted. The full amount goes to the
     * customer's wallet and the booking ends as CANCELLED / REFUNDED. Only when the wallet can't take it does the
     * payment wait for finance as REFUND_REVIEW, as before.
     */
    private void unusablePayment(BookingRequest r,Job job,GatewayNotice n) {
        r.setGatewayPaymentId(n.paymentId());
        if(wallets.refundLateCardPayment(r.getUserId(),job.getJobId(),n.amount(),r.getPaymentFundingMode(),n.paymentId())) {
            r.setPaymentStatus("REFUNDED");job.setPaymentStatus("REFUNDED");
            if(UNPAID_ACTIVE.contains(r.getStatus())) {
                if(r.getOutcomeReason()==null) r.setOutcomeReason("PAYMENT_NOT_USABLE");
                stop(r,"CANCELLED","PAYMENT_REFUNDED_TO_WALLET");
            } else event(r,r.getUserId(),null,"PAYMENT_REFUNDED_TO_WALLET",null);
            return;
        }
        r.setPaymentStatus("REFUND_REVIEW");job.setPaymentStatus("PAID_REVIEW");stop(r,"PAYMENT_REVIEW");
    }
    private void applyNotice(GatewayNotice n) {
        if(n.orderId()==null || n.orderId().isBlank() || n.paymentId()==null || n.paymentId().isBlank()
                || n.amount()==null || n.currency()==null) throw new IllegalArgumentException("Missing payment notification field");
        var requestId=requests.findIdByPaymentOrderId(n.orderId()).orElseGet(() ->
                notices.findFirstByPaymentOrderIdOrderByNoticeIdAsc(n.orderId())
                    .map(BookingPaymentNotice::getRequestId).orElseThrow(() -> new ResourceNotFoundException("Payment order not found")));
        var r=locked(requestId); var job=jobs.lockPaymentJob(r.getJobId()).orElseThrow();
        if("MOCK".equals(r.getPaymentFundingMode()))throw new ConflictException("Merchant notifications cannot fund mock bookings");
        boolean genieOrder=FundingModes.in(Set.of(FundingModes.GENIE,FundingModes.GENIE_SANDBOX),r.getPaymentFundingMode());
        if(genieOrder!=GenieBookingCheckout.PROVIDER.equals(n.gateway()))
            throw new ConflictException("Payment notification came from a different gateway than the checkout");
        if(!"CARD".equals(job.getPaymentMethod()))throw new ConflictException("Gateway notifications cannot fund WALLET bookings");
        if(!job.getCurrencyCode().equals(n.currency()) || job.getExpectedAmount().compareTo(n.amount())!=0)
            throw new IllegalArgumentException("Payment amount or currency mismatch");
        String status=n.statusCode();
        if(!Set.of("2","0","-1","-2","-3").contains(status)) throw new IllegalArgumentException("Unknown payment status");
        var previous=notices.lockByPaymentIdAndStatusCode(n.paymentId(),status);
        if(previous.isPresent()) {
            if(!r.getRequestId().equals(previous.get().getRequestId())) throw new ConflictException("Payment belongs to another order");
            return;
        }
        var notice=new BookingPaymentNotice();notice.setRequestId(r.getRequestId());notice.setPaymentId(n.paymentId());
        notice.setPaymentOrderId(n.orderId());
        notice.setStatusCode(status);notice.setReceivedAt(Instant.now());notices.saveAndFlush(notice);
        if(!Objects.equals(r.getPaymentOrderId(),n.orderId())) {
            if("2".equals(status)) {
                if(Set.of("PAID","SETTLED","CHARGEDBACK").contains(r.getPaymentStatus()))event(r,r.getUserId(),null,"DUPLICATE_PAYMENT_REVIEW",null);
                else unusablePayment(r,job,n);
            }
            if("-3".equals(status))event(r,r.getUserId(),null,"PAYMENT_REVIEW_REQUIRED",null);
            return; // A stale failed order cannot fail a newer checkout.
        }
        if("-3".equals(status)) {
            if(r.getGatewayPaymentId()!=null && !r.getGatewayPaymentId().equals(n.paymentId())) {
                event(r,r.getUserId(),null,"DUPLICATE_PAYMENT_REVIEW",null);return;
            }
            r.setPaymentStatus("CHARGEDBACK"); job.setPaymentStatus("CHARGEDBACK");
            wallets.freezeCardSettlement(r.getUserId(),job.getJobId());
            event(r,r.getUserId(),null,"PAYMENT_REVIEW_REQUIRED",null); return;
        }
        if("2".equals(status)) {
            if("CHARGEDBACK".equals(r.getPaymentStatus())) return;
            if("PAID".equals(r.getPaymentStatus())) {
                if(!n.paymentId().equals(r.getGatewayPaymentId())) {
                    event(r,r.getUserId(),null,"DUPLICATE_PAYMENT_REVIEW",null);
                }
                return;
            }
            if(!n.acceptedMethod()) {unusablePayment(r,job,n);return;}
            if(!Set.of("PAYMENT_PENDING","PAYMENT_RECONCILIATION").contains(r.getStatus())
                    || !"AWAITING_PAYMENT".equals(job.getJobStatus()) || "CHARGEDBACK".equals(r.getPaymentStatus())) {
                unusablePayment(r,job,n);return;
            }
            var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
            if(!job.getStartDatetime().atZone(zone).toInstant().isAfter(Instant.now())) {unusablePayment(r,job,n);return;}
            r.setGatewayPaymentId(n.paymentId());r.setPaymentStatus("PAID");job.setPaymentStatus("PAID");
            confirmService(r,job);
        } else if(Set.of("-1","-2").contains(status) && Set.of("PAYMENT_PENDING","PAYMENT_RECONCILIATION").contains(r.getStatus())) {
            r.setGatewayPaymentId(n.paymentId()); r.setPaymentStatus("FAILED"); job.setPaymentStatus("FAILED");
            // The checkout was started inside a valid window, so the first failure opens the retry window
            // even when the initial 2-minute window ran out while the gateway was pending.
            startRetryWindow(r,job);
            if(r.getConfirmationExpiresAt()!=null && Instant.now().isBefore(r.getConfirmationExpiresAt())) {
                r.setStatus("AWAITING_CUSTOMER_CONFIRMATION");
                paymentFailedEvents(r,job);
            } else stop(r,"EXPIRED");
        }
        // Pending or stale failure callbacks never undo a successful payment.
    }
    @Transactional
    public Codes customerCodes(Long userId,Long jobId) {
        var r=requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(!userId.equals(r.getUserId())) throw new ResourceNotFoundException("Booking request not found");
        r=locked(r.getRequestId()); var job=jobs.findById(jobId).orElseThrow(); requireCodeWindow(r,job);
        if("CONFIRMED".equals(r.getStatus())) {
            // Refresh legacy six-digit codes without resetting failed attempts or expiry.
            if(codes.decrypt(r.getStartCode()).length()!=4)r.setStartCode(codes.encrypt(codes.generate()));
            return new Codes("START",codes.decrypt(r.getStartCode()),r.getCodeExpiresAt());
        }
        throw new ConflictException("No verification code is available in this booking state");
    }
    @Transactional
    public Transition verifyStartCode(Long userId,Long jobId,String value) {
        var found=requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        var r=locked(found.getRequestId()); var job=jobs.lockPaymentJob(jobId).orElseThrow();
        if(!providerId(userId).equals(job.getAssignedServiceProviderId())) throw new ResourceNotFoundException("Booking not found");
        String expected="CONFIRMED", next="IN_PROGRESS";
        // Repeated successful transitions are idempotent; no second code can trigger another transition.
        if(next.equals(r.getStatus())) return new Transition(true,next);
        // Auto-cancel and START lock the same rows in the same order, so only one of them can win.
        if("CANCELLED".equals(r.getStatus()) && autoCancel!=null && autoCancel.autoCancelled(jobId))
            throw new ConflictException("This booking was cancelled automatically because it was not started in time","BOOKING_AUTO_CANCELLED");
        if(!expected.equals(r.getStatus()) || !paymentReady(job)) throw new ConflictException("Booking cannot transition in its current state");
        requireCodeWindow(r,job);
        int attempts=r.getStartAttempts();
        if(attempts>=5) return new Transition(false,"CODE_LOCKED");
        if(!codes.matches(r.getStartCode(),value)) {
            r.setStartAttempts(attempts+1);
            return new Transition(false,attempts+1>=5?"CODE_LOCKED":"INVALID_CODE");
        }
        r.setStatus(next);job.setJobStatus(next);
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        job.setActualStartDatetime(LocalDateTime.now(zone));r.setStartCode(null);
        event(r,r.getUserId(),null,"BOOKING_STARTED",null);
        return new Transition(true,next);
    }
    @Transactional
    public Transition requestCompletion(Long userId,Long jobId) {
        var found=requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        var r=locked(found.getRequestId());var job=jobs.lockPaymentJob(jobId).orElseThrow();
        if(!providerId(userId).equals(job.getAssignedServiceProviderId())) throw new ResourceNotFoundException("Booking not found");
        if(Set.of("AWAITING_COMPLETION_CONFIRMATION","COMPLETED").contains(r.getStatus()))return new Transition(true,r.getStatus());
        if(!"IN_PROGRESS".equals(r.getStatus()) || !"IN_PROGRESS".equals(job.getJobStatus()) || !paymentReady(job))
            throw new ConflictException("Only an in-progress paid booking can request completion");
        r.setStatus("AWAITING_COMPLETION_CONFIRMATION");job.setJobStatus("AWAITING_COMPLETION_CONFIRMATION");
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        job.setActualEndDatetime(LocalDateTime.now(zone));
        event(r,r.getUserId(),null,"COMPLETION_REQUESTED",null);
        event(r,userId,null,"COMPLETION_REQUESTED",null);
        return new Transition(true,r.getStatus());
    }
    @Transactional
    public Transition confirmCompletion(Long userId,Long jobId) {
        var r=requests.lockByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        if(!userId.equals(r.getUserId()))throw new ResourceNotFoundException("Booking not found");
        var job=jobs.lockPaymentJob(jobId).orElseThrow();
        if("COMPLETED".equals(r.getStatus())){
            settleRequest(userId,job);return new Transition(true,"COMPLETED");
        }
        if(!"AWAITING_COMPLETION_CONFIRMATION".equals(r.getStatus())
                || !"AWAITING_COMPLETION_CONFIRMATION".equals(job.getJobStatus()) || !paymentReady(job))
            throw new ConflictException("The provider must request completion before the customer confirms");
        r.setStatus("COMPLETED");job.setJobStatus("COMPLETED");job.setCompletionConfirmedAt(Instant.now());
        settleRequest(userId,job);
        event(r,r.getUserId(),null,"BOOKING_COMPLETED",null);
        event(r,providers.findById(job.getAssignedServiceProviderId()).orElseThrow().getUserId(),null,"BOOKING_COMPLETED",null);
        // Confirming an extension also confirms the earlier part it continued, when that part is waiting too.
        if(r.getExtendsJobId()!=null && requests.findByJobId(r.getExtendsJobId())
                .filter(parent -> userId.equals(parent.getUserId()) && "AWAITING_COMPLETION_CONFIRMATION".equals(parent.getStatus())).isPresent())
            confirmCompletion(userId,r.getExtendsJobId());
        return new Transition(true,"COMPLETED");
    }
    @Transactional
    public void resetCode(Long actorId,Long jobId,String reason) {
        var found=requests.findByJobId(jobId).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));
        var r=locked(found.getRequestId());var job=jobs.lockPaymentJob(jobId).orElseThrow();
        if(!"CONFIRMED".equals(r.getStatus()) || !paymentReady(job))
            throw new ConflictException("Only a paid booking waiting to start can receive a replacement start code");
        String replacement=codes.encrypt(codes.generate());
        r.setStartCode(replacement);r.setStartAttempts(0);
        r.setCodeExpiresAt(Instant.now().plus(Duration.ofHours(24)));
        audit.record(actorId,"BOOKING_CODE_RESET","BOOKING_REQUEST",r.getRequestId(),null,Map.of("reason",reason,"jobId",jobId,"state",r.getStatus()));
        event(r,r.getUserId(),null,"BOOKING_CODE_REPLACED",null);
    }
    @Transactional
    public View resolveUnpaid(Long actorId,Long requestId,String evidence) {
        var r=locked(requestId);
        if(!Set.of("PAYMENT_PENDING","PAYMENT_RECONCILIATION").contains(r.getStatus())
                || notices.existsByRequestIdAndStatusCode(requestId,"2"))
            throw new ConflictException("Only an outstanding payment without a recorded success can be resolved as unpaid");
        String old=r.getStatus();r.setPaymentStatus("UNPAID_REVIEWED");
        jobs.lockPaymentJob(r.getJobId()).orElseThrow().setPaymentStatus("UNPAID_REVIEWED");stop(r,"PAYMENT_FAILED");
        audit.record(actorId,"BOOKING_PAYMENT_REVIEWED_UNPAID","BOOKING_REQUEST",requestId,Map.of("status",old),
                Map.of("evidence",evidence,"orderId",r.getPaymentOrderId()));
        // Late success is recorded for refund review, never assigned after capacity was released.
        return view(r);
    }
    private void requireCodeWindow(BookingRequest r,Job job) {
        var zone=ZoneId.of(markets.findById(job.getMarketId()).orElseThrow().getTimezone());
        if(r.getCodeExpiresAt()==null || !Instant.now().isBefore(r.getCodeExpiresAt())
                || Instant.now().isBefore(job.getStartDatetime().atZone(zone).toInstant().minus(Duration.ofMinutes(30))))
            throw new ConflictException("Verification code is outside its service window");
    }
    @Transactional(readOnly=true)
    public List<BookingDispatchEvent> events(Long userId,Long after) {
        return events.findTop100ByUserIdAndEventIdGreaterThanOrderByEventIdAsc(userId,after);
    }
    @Transactional
    public void expire(Long requestId) { tick(locked(requestId)); }
    private void tick(BookingRequest r) {
        if("MATCHING".equals(r.getStatus())) {
            var pending=offers.findAllByRequestIdOrderByOfferIdAsc(r.getRequestId()).stream().filter(o -> "PENDING".equals(o.getStatus())).toList();
            if(!Instant.now().isBefore(r.getExpiresAt())) {stop(r,"UNMATCHED");return;}
            for(var offer:pending) {
                if(!Instant.now().isBefore(offer.getExpiresAt())) {
                    offer.setStatus("EXPIRED");
                    event(r,providers.findById(offer.getProviderId()).orElseThrow().getUserId(),offer.getOfferId(),"OFFER_EXPIRED",null);
                }
            }
            if(pending.stream().noneMatch(o -> "PENDING".equals(o.getStatus())))
                dispatch(r,policies.findById(r.getOptionId()).orElseThrow());
        } else if("AWAITING_CUSTOMER_CONFIRMATION".equals(r.getStatus()) && !Instant.now().isBefore(r.getConfirmationExpiresAt())) stop(r,"EXPIRED");
        else if(PENDING_PAYMENT.contains(r.getStatus()) && r.getPaymentStartedAt()!=null
                && Instant.now().isAfter(r.getPaymentStartedAt().plus(PAYMENT_REVIEW_AFTER))) {
            // No outcome within 15 minutes: Genie is asked first, then the booking is cancelled and capacity
            // released. A success arriving later goes to refund review (see applyNotice).
            var done=cancelPendingPayment(r,"PAYMENT_TIMEOUT","BOOKING_AUTO_CANCELLED",true);
            if("CANCELLED".equals(done.getStatus()) && "PAYMENT_TIMEOUT".equals(done.getOutcomeReason()) && done.getJobId()!=null)
                jobs.findById(done.getJobId()).ifPresent(job ->
                    providers.findById(job.getAssignedServiceProviderId()).ifPresent(provider ->
                            event(done,provider.getUserId(),null,"PROVIDER_BOOKING_AUTO_CANCELLED",null)));
        }
    }
    /** The refund policy in force now for this booking's market and service, or null when none is configured. */
    Long currentRefundPolicyId(Job job) {
        if(refundPolicies==null || job.getMarketId()==null) return null;
        Long offeringId=marketOfferings==null || job.getServiceProviderTypeId()==null ? null
                : marketOfferings.findByMarketIdAndServiceProviderTypeId(job.getMarketId(),job.getServiceProviderTypeId())
                        .map(com.jobhub.entity.market.MarketServiceOffering::getOfferingId).orElse(null);
        // Must not use resolve(): its "not found" exception would mark this booking transaction rollback-only
        // even when caught here, turning every confirmation without a policy into a 500 at commit.
        return refundPolicies.effectivePolicyId(job.getMarketId(),offeringId).orElse(null);
    }
    /** Cancels a confirmed booking: offers, job status and customer/provider events. Money is handled by the caller. */
    /** No-show complaint filed: the paid, unstarted booking waits for admin review (start code and cancellation blocked). */
    void markNoShowReview(BookingRequest r,Job job) {
        r.setStatus("NO_SHOW_REVIEW");job.setJobStatus("NO_SHOW_REVIEW");r.setStartCode(null);
    }
    void notifyUser(BookingRequest r,Long userId,String type) {event(r,userId,null,type,null);}
    void cancelConfirmed(BookingRequest r,Long providerUserId,String providerEvent) {
        stop(r,"CANCELLED");
        if(providerUserId!=null) event(r,providerUserId,null,providerEvent,null);
    }
    /** Auto-cancel: same as cancelConfirmed, but the customer gets BOOKING_AUTO_CANCELLED instead of BOOKING_CANCELLED. */
    void autoCancelConfirmed(BookingRequest r,Long providerUserId) {
        r.setOutcomeReason("SYSTEM_AUTO_CANCELLED");
        stop(r,"CANCELLED","BOOKING_AUTO_CANCELLED");r.setStartCode(null);
        if(providerUserId!=null) event(r,providerUserId,null,"PROVIDER_BOOKING_AUTO_CANCELLED",null);
    }
    private void stop(BookingRequest r,String status) {stop(r,status,"BOOKING_"+status);}
    private void stop(BookingRequest r,String status,String customerEvent) {
        if("EXPIRED".equals(status) && r.getOutcomeReason()==null) r.setOutcomeReason("CONFIRMATION_TIMEOUT");
        r.setStatus(status);
        for(var offer:offers.findAllByRequestIdOrderByOfferIdAsc(r.getRequestId())) {
            if(Set.of("PENDING","ACCEPTED").contains(offer.getStatus())) {
                offer.setStatus("CANCELLED");
                event(r,providers.findById(offer.getProviderId()).orElseThrow().getUserId(),offer.getOfferId(),"OFFER_CANCELLED",null);
            }
        }
        if(r.getJobId()!=null) jobs.lockPaymentJob(r.getJobId()).ifPresent(j -> j.setJobStatus("CANCELLED"));
        event(r,r.getUserId(),null,customerEvent,null);
    }
    private void event(BookingRequest r,Long userId,Long offerId,String type,Instant expiry) {
        event(r,userId,offerId,type,expiry,Instant.now(),null);
    }
    private void event(BookingRequest r,Long userId,Long offerId,String type,Instant expiry,Instant createdAt,java.util.Map<String,String> context) {
        var e=new BookingDispatchEvent();e.setUserId(userId);e.setRequestId(r.getRequestId());e.setOfferId(offerId);
        e.setEventType(type);e.setCreatedAt(createdAt);e.setNextDeliveryAt(Instant.now());e.setExpiresAt(expiry);events.save(e);
        if(notifications!=null) notifications.record(e,r.getUserId(),r.getJobId(),context);
    }
    private BookingRequest locked(Long id) {return requests.lockById(id).orElseThrow(() -> new ResourceNotFoundException("Booking request not found"));}
    private BookingRequest owned(Long userId,Long id) {var r=locked(id);if(!userId.equals(r.getUserId()))throw new ResourceNotFoundException("Booking request not found");return r;}
    private Long providerId(Long userId) {return providers.findByUserId(userId).orElseThrow(() -> new ResourceNotFoundException("Provider not found")).getServiceProviderId();}
    private View view(BookingRequest r) {
        var active=offers.findAllByRequestIdOrderByOfferIdAsc(r.getRequestId()).stream()
                .filter(o -> Set.of("PENDING","ACCEPTED").contains(o.getStatus())).findFirst().orElse(null);
        var job=r.getJobId()==null?null:jobs.findById(r.getJobId()).orElse(null);
        var times=ServiceTimes.of(job,id -> markets.findById(id));
        LocalDateTime start,end; Long marketId;
        if(job!=null){start=job.getStartDatetime();end=job.getExpectedEndDatetime();marketId=job.getMarketId();}
        else{
            var b=payloadBooking(r);
            start=b==null?null:b.startDatetime()!=null?b.startDatetime():b.requestedPickupTime();
            end=b==null?null:b.expectedEndDatetime();marketId=r.getMarketId();
        }
        var market=MarketTime.of(marketId,start,end,id -> markets.findById(id));
        var auto=autoCancel==null?AutoCancelRules.Info.NONE:autoCancel.info(job);
        return new View(r.getRequestId(),r.getStatus(),r.getSelectionMode(),active==null?null:active.getOfferId(),
                active==null?null:active.getProviderId(),active==null?null:active.getExpiresAt(),r.getConfirmationExpiresAt(),
                r.getJobId(),r.getPaymentStatus(),r.getQuotedAmount(),r.getCurrencyCode(),
                r.getPlatformFeePercentage(),r.getPlatformFee(),r.getProviderEarnings(),
                r.getSettlementStatus(),r.getSettlementOperationId(),r.getPaymentFundingMode(),requestMethod(r),
                times.actualStartedAt(),times.actualFinishedAt(),times.completionConfirmedAt(),
                market.marketId(),market.marketTimezone(),start,end,market.startUtc(),market.endUtc(),
                auto.autoCancelAt(),auto.autoCancelHold(),auto.cancellation(),r.getExtraAmount(),r.getExtendsJobId(),
                r.getPaymentStartedAt(),paymentReviewAt(r));
    }
    private static final Duration PAYMENT_REVIEW_AFTER=Duration.ofMinutes(15);
    private static Instant paymentReviewAt(BookingRequest r) {
        return "PAYMENT_PENDING".equals(r.getStatus()) && r.getPaymentStartedAt()!=null
                ? r.getPaymentStartedAt().plus(PAYMENT_REVIEW_AFTER) : null;
    }
    private CreateBookingRequest payloadBooking(BookingRequest r) {
        if(r.getPayloadJson()==null)return null;
        try{return read(r.getPayloadJson(),Create.class).booking();}catch(IllegalStateException e){return null;}
    }
    private BigDecimal zero(BigDecimal value){return value==null?new BigDecimal("0.00"):value;}
    private BigDecimal net(BigDecimal gross,BigDecimal fee,BigDecimal saved){return saved==null?gross.subtract(zero(fee)):saved;}
    private String write(Object value) {try{return mapper.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException("Cannot encode booking request",e);}}
    private <T>T read(String json,Class<T> type) {try{return mapper.readValue(json,type);}catch(Exception e){throw new IllegalStateException("Cannot read booking request",e);}}
    private List<Candidate> readCandidates(String json) {try{return mapper.readValue(json,new TypeReference<List<Candidate>>(){});}catch(Exception e){throw new IllegalStateException("Cannot read candidates",e);}}
    private String sha256(String value) {try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
