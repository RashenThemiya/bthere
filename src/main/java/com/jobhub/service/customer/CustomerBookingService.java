package com.jobhub.service.customer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.job.BookingResponse;
import com.jobhub.dto.job.CreateBookingRequest;
import com.jobhub.entity.customer.Customer;
import com.jobhub.entity.job.Job;
import com.jobhub.entity.job.JobCustomFieldAnswer;
import com.jobhub.entity.job.JobProviderAssignment;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.customer.CustomerRepository;
import com.jobhub.repository.job.JobRepository;
import com.jobhub.repository.job.JobCustomFieldAnswerRepository;
import com.jobhub.repository.job.JobProviderAssignmentRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.repository.provider.*;
import com.jobhub.service.market.ServicePricingService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.Locale;
import java.util.LinkedHashSet;

@Service
@RequiredArgsConstructor
public class CustomerBookingService {

    private final CustomerRepository customerRepository;
    private final JobRepository jobRepository;
    private final JobCustomFieldAnswerRepository answerRepository;
    private final JobProviderAssignmentRepository jobProviderRepository;
    private final ServiceProviderTypeAssignmentRepository assignmentRepository;
    private final ProviderServiceOptionRepository providerOptionRepository;
    private final ServiceOptionRepository optionRepository;
    private final ServiceProviderServiceAreaRepository areaRepository;
    private final ServiceProviderMarketRepository providerMarketRepository;
    private final MarketRepository marketRepository;
    private final ServiceCustomFieldRepository customFieldRepository;
    private final ServicePricingService pricingService;
    private final ObjectMapper objectMapper;
    private final ProviderSearchFields providerSearchFields;
    private final CustomerRequirementsService customerRequirementsService;
    private final CustomerAvailabilityService availabilityService;
    private final com.jobhub.service.upload.S3PrivateDocumentService privateDocuments;
    private final com.jobhub.service.finance.WalletService walletService;
    private final com.jobhub.repository.job.BookingRequestPolicyRepository requestPolicies;
    // Optional (field-injected so existing constructors and tests stay unchanged).
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AutoCancelRules autoCancel;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jobhub.repository.job.BookingRequestRepository bookingRequestLookup;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.jobhub.repository.provider.ServiceProviderTypeRepository serviceTypeLookup;

    @Transactional
    public BookingResponse create(Long userId, CreateBookingRequest request) {
        if (requestPolicies.findById(request.optionId()).filter(com.jobhub.entity.job.BookingRequestPolicy::isEnabled).isPresent()) {
            throw new com.jobhub.exception.ConflictException("Use booking-requests for this option; provider acceptance and payment confirmation are required");
        }
        PreparedBooking prepared = prepare(userId, request, true, true);
        Job job = jobRepository.save(prepared.job());
        saveProviderAssignments(job.getJobId(), prepared.providerIds());
        saveAnswers(job.getJobId(), prepared.answers());
        if ("WALLET".equals(job.getPaymentMethod())) walletService.reserveBooking(userId, job.getJobId());
        return response(job);
    }

    /** Internal dispatch entry point: saved jobs reserve capacity before customer payment confirmation. */
    @Transactional
    public Job reserveRequestBooking(Long userId, CreateBookingRequest request) {
        if (!Set.of("CARD","WALLET").contains(request.paymentMethod())) throw new IllegalArgumentException("Booking requests support CARD or WALLET");
        // Notice was checked when the request was created; provider acceptance can come later.
        PreparedBooking prepared = prepare(userId, request, true, false);
        Job job = prepared.job();
        job.setJobStatus("AWAITING_PAYMENT");
        job.setPaymentStatus("PENDING");
        jobRepository.saveAndFlush(job);
        saveProviderAssignments(job.getJobId(), prepared.providerIds());
        saveAnswers(job.getJobId(), prepared.answers());
        return job;
    }

    @Transactional(readOnly = true)
    public void validateRequestFields(Long userId, CreateBookingRequest request) {
        var option = optionRepository.findByOptionIdAndServiceProviderTypeId(request.optionId(), request.serviceTypeId())
                .filter(o -> o.activeForService(request.serviceTypeId()))
                .orElseThrow(() -> new ResourceNotFoundException("Active service option not found"));
        customerRequirementsService.requireEligible(userId, request.serviceTypeId(), request.optionId());
        resolvePaymentMethod(option, request.paymentMethod());
        resolveTime(option, request);
        validateAnswers(userId, request.serviceTypeId(), request.optionId(),
                request.answers() == null ? List.of() : request.answers());
    }

    /** Internal response mapping; the dispatch service must first verify assignment ownership. */
    @Transactional(readOnly = true)
    public BookingResponse dispatchResponse(Job job) { return response(job); }

    @Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public com.jobhub.dto.job.BookingQuoteResponse quote(Long userId, CreateBookingRequest request) {
        return quote(userId, request, false);
    }

    /** Customer-facing quote: also enforces the option's booking notice. Dispatch uses {@link #quote(Long, CreateBookingRequest)}. */
    @Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public com.jobhub.dto.job.BookingQuoteResponse customerQuote(Long userId, CreateBookingRequest request) {
        return quote(userId, request, true);
    }

    private com.jobhub.dto.job.BookingQuoteResponse quote(Long userId, CreateBookingRequest request, boolean checkNotice) {
        Job job = prepare(userId, request, false, checkNotice).job();
        return new com.jobhub.dto.job.BookingQuoteResponse(job.getRateId(), job.getCurrencyCode(),
                job.getExpectedAmount(), job.getStartDatetime(), job.getExpectedEndDatetime(),
                job.getEstimatedDistanceKm(), read(job.getPricingSelectionsJson()), read(job.getPricingSnapshotJson()),
                job.getPlatformFeePercentage(),job.getPlatformFee(),job.getProviderEarnings());
    }

    /**
     * Provider-less price preview for the booking form. Booking answers are not required and
     * nothing is saved, reserved or charged; the accepted provider's quote is still authoritative.
     */
    @Transactional(readOnly = true)
    public com.jobhub.dto.job.BookingQuoteResponse estimate(com.jobhub.dto.job.BookingRequestsApi.Estimate input) {
        CreateBookingRequest request = input.booking();
        if (request.providerId() != null || request.providerIds() != null && !request.providerIds().isEmpty()) {
            throw new IllegalArgumentException("Estimate does not take a provider; use quote for a selected provider");
        }
        ServiceOption option = optionRepository.findByOptionIdAndServiceProviderTypeId(
                        request.optionId(), request.serviceTypeId())
                .filter(item -> item.activeForService(request.serviceTypeId()))
                .orElseThrow(() -> new ResourceNotFoundException("Active service option not found"));
        Market market = marketRepository.findById(input.marketId())
                .orElseThrow(() -> new ResourceNotFoundException("Market not found"));
        availabilityService.requireOffering(market.getMarketId(), request.serviceTypeId());
        String mode = request.deliveryMode().trim().toUpperCase(Locale.ROOT);
        if (!option.getDeliveryModes().contains(mode)) {
            throw new IllegalArgumentException("Delivery mode is not enabled for this option");
        }
        if (!"ONLINE".equals(mode) && !option.isLocationEnabled()) {
            throw new IllegalArgumentException("Physical locations are disabled for this option");
        }
        BookingTime time = resolveTime(option, request);
        java.time.ZoneId marketZone = java.time.ZoneId.of(market.getTimezone());
        if (java.time.Duration.between(time.start(), time.end()).compareTo(java.time.Duration.ofDays(31)) > 0) {
            throw new IllegalArgumentException("Choose a future interval of at most 31 days");
        }
        BookingNoticeService.require(marketZone, time.start(), BookingNoticeService.minutes(option));
        CustomerDiscoveryService.requireUnambiguous(marketZone, time.start(), time.end());
        Route route = resolveRoute(option, request, null);
        // Area prices use the same point the booking will: route destination, customer meeting
        // point, or (before a provider location exists) the customer's search location.
        BigDecimal latitude = null;
        BigDecimal longitude = null;
        if ("ROUTE_BASED".equals(schedulingModel(option))) {
            latitude = route.destinationLatitude();
            longitude = route.destinationLongitude();
        } else if ("PROVIDER_TO_CUSTOMER".equals(mode)) {
            if (request.meetingPoint() == null) throw new IllegalArgumentException("Customer meeting point is required");
            latitude = request.meetingPoint().latitude();
            longitude = request.meetingPoint().longitude();
        } else if ("CUSTOMER_TO_PROVIDER".equals(mode) && input.searchLocation() != null) {
            latitude = input.searchLocation().latitude();
            longitude = input.searchLocation().longitude();
        }
        ServicePricingService.Price price = pricingService.calculate(
                market.getMarketId(), option.getServiceProviderTypeId(), request.optionId(),
                schedulingModel(option), time.start(), time.end(), route.distanceKm(),
                latitude, longitude, request.pricingSelections());
        return new com.jobhub.dto.job.BookingQuoteResponse(price.rateId(), market.getDefaultCurrency(),
                price.amount(), time.start(), time.end(), route.distanceKm(),
                objectMapper.valueToTree(price.pricingSelections()), objectMapper.valueToTree(price.pricingSnapshot()),
                price.feeAllocation().percentage(), price.feeAllocation().platformFee(),
                price.feeAllocation().providerEarnings());
    }

    private PreparedBooking prepare(Long userId, CreateBookingRequest request, boolean locked, boolean checkNotice) {
        Customer customer = customerRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Complete the customer profile first"));
        ServiceOption option = optionRepository.findByOptionIdAndServiceProviderTypeId(
                        request.optionId(), request.serviceTypeId())
                .filter(item -> item.activeForService(request.serviceTypeId()))
                .orElseThrow(() -> new ResourceNotFoundException("Active service option not found"));
        customerRequirementsService.requireEligible(userId, request.serviceTypeId(), request.optionId());
        List<Long> providerIds = resolveProviderIds(option, request);
        if (locked) availabilityService.lockProviders(providerIds);
        List<ServiceProviderTypeAssignment> assignments = providerIds.stream()
                .map(providerId -> requireApprovedProvider(providerId,
                        request.serviceTypeId(), request.optionId()))
                .toList();
        ServiceProviderTypeAssignment assignment = assignments.get(0);
        String mode = request.deliveryMode().trim().toUpperCase(Locale.ROOT);
        if (!option.getDeliveryModes().contains(mode)) {
            throw new IllegalArgumentException("Delivery mode is not enabled for this option");
        }
        String paymentMethod = resolvePaymentMethod(option, request.paymentMethod());

        BookingTime time = resolveTime(option, request);
        Location location = resolveLocation(assignment, option, mode, request);
        Route route = resolveRoute(option, request, location);
        Map<ServiceCustomField, JsonNode> validatedAnswers = validateAnswers(
                userId, request.serviceTypeId(), request.optionId(),
                request.answers() == null ? List.of() : request.answers());
        ServiceProviderMarket providerMarket = providerMarketRepository
                .findByServiceProviderIdAndStatus(providerIds.get(0), "ACTIVE")
                .orElseThrow(() -> new IllegalArgumentException("Provider has no active market"));
        Market market = marketRepository.findById(providerMarket.getMarketId())
                .orElseThrow(() -> new ResourceNotFoundException("Market not found"));
        availabilityService.requireOffering(market.getMarketId(), request.serviceTypeId());
        java.time.ZoneId marketZone = java.time.ZoneId.of(market.getTimezone());
        if (java.time.Duration.between(time.start(), time.end()).compareTo(java.time.Duration.ofDays(31)) > 0) {
            throw new IllegalArgumentException("Choose a future interval of at most 31 days");
        }
        // Dispatch re-prepares a request after the customer created it, so only customer entry points check notice.
        if (checkNotice) BookingNoticeService.require(marketZone, time.start(), BookingNoticeService.minutes(option));
        CustomerDiscoveryService.requireUnambiguous(marketZone, time.start(), time.end());
        for (var selected : assignments) {
            if (!availabilityService.qualified(selected, option, market.getMarketId())
                    || !availabilityService.scheduled(selected, option, time.start(), time.end())) {
                throw new IllegalArgumentException("Provider is not available for this market and schedule");
            }
            // Check coverage for every team member, not only the primary provider.
            Location memberLocation = resolveLocation(selected, option, mode, request);
            Integer capacity = memberLocation.providerLocationId() == null ? null
                    : areaRepository.findById(memberLocation.providerLocationId()).map(ServiceProviderServiceArea::getCapacity).orElse(null);
            if (availabilityService.remaining(selected, option, memberLocation.providerLocationId(), capacity,
                    time.start(), time.end(), locked) < 1) {
                throw new IllegalArgumentException("Provider capacity changed; search again");
            }
        }
        BigDecimal pricingLatitude = "ROUTE_BASED".equals(schedulingModel(option))
                ? route.destinationLatitude() : location.latitude();
        BigDecimal pricingLongitude = "ROUTE_BASED".equals(schedulingModel(option))
                ? route.destinationLongitude() : location.longitude();
        ServicePricingService.Price price = pricingService.calculate(
                market.getMarketId(), option.getServiceProviderTypeId(), request.optionId(),
                schedulingModel(option), time.start(), time.end(), route.distanceKm(),
                pricingLatitude, pricingLongitude, request.pricingSelections());
        for (var selected : assignments) {
            providerSearchFields.requirePricingSelections(selected, request.optionId(), price.pricingSelections());
        }

        Job job = new Job();
        job.setMarketId(market.getMarketId());
        job.setCurrencyCode(market.getDefaultCurrency());
        job.setCustomerId(customer.getCustomerId());
        job.setServiceProviderTypeId(request.serviceTypeId());
        job.setServiceOptionId(request.optionId());
        job.setAssignedServiceProviderId(providerIds.get(0));
        job.setFulfillmentModel(fulfillmentModel(option));
        job.setCapacityUsed(1);
        job.setDeliveryMode(mode);
        job.setSchedulingModel(schedulingModel(option));
        job.setProviderLocationId(location.providerLocationId());
        job.setMeetingPointName(location.name());
        job.setLatitude(location.latitude());
        job.setLongitude(location.longitude());
        job.setAddressLine1(location.addressLine1());
        job.setAddressLine2(location.addressLine2());
        job.setCity(location.city());
        job.setDistrict(location.district());
        job.setProvince(location.province());
        job.setPostalCode(location.postalCode());
        job.setCountry(location.country());
        job.setLocationInstructions(location.instructions());
        job.setStartDatetime(time.start());
        job.setExpectedEndDatetime(time.end());
        job.setDestinationLatitude(route.destinationLatitude());
        job.setDestinationLongitude(route.destinationLongitude());
        job.setDestinationAddress(route.destinationAddress());
        job.setEstimatedDistanceKm(route.distanceKm());
        job.setEstimatedDurationMinutes(route.durationMinutes());
        job.setRateId(price.rateId());
        job.setPricingSelectionsJson(write(objectMapper.valueToTree(price.pricingSelections())));
        job.setPricingSnapshotJson(write(objectMapper.valueToTree(price.pricingSnapshot())));
        job.setExpectedAmount(price.amount());
        job.setPlatformFeePercentage(price.feeAllocation().percentage());
        job.setPlatformFee(price.feeAllocation().platformFee());
        job.setProviderEarnings(price.feeAllocation().providerEarnings());
        job.setTotalAmount(price.amount());
        job.setCustomerNote(trim(request.customerNote()));
        job.setJobStatus("PENDING");
        job.setPaymentMethod(paymentMethod);
        job.setPaymentStatus("PENDING");
        return new PreparedBooking(job, providerIds, validatedAnswers);
    }

    private record PreparedBooking(Job job, List<Long> providerIds,
                                   Map<ServiceCustomField, JsonNode> answers) {}

    private BookingTime resolveTime(ServiceOption option, CreateBookingRequest request) {
        if ("TIME_BASED".equals(schedulingModel(option))) {
            if (request.startDatetime() == null || request.expectedEndDatetime() == null
                    || !request.startDatetime().isBefore(request.expectedEndDatetime())) {
                throw new IllegalArgumentException(
                        "TIME_BASED booking requires startDatetime before expectedEndDatetime");
            }
            if (request.requestedPickupTime() != null
                    || request.pickup() != null || request.destination() != null) {
                throw new IllegalArgumentException(
                        "TIME_BASED booking cannot contain route fields");
            }
            return new BookingTime(request.startDatetime(), request.expectedEndDatetime());
        }
        if ("ROUTE_BASED".equals(schedulingModel(option))) {
            if (request.requestedPickupTime() == null
                    || request.pickup() == null || request.destination() == null) {
                throw new IllegalArgumentException(
                        "ROUTE_BASED booking requires requestedPickupTime, pickup and destination");
            }
            if (request.startDatetime() != null || request.expectedEndDatetime() != null
                    || request.meetingPoint() != null || request.providerLocationId() != null) {
                throw new IllegalArgumentException(
                        "ROUTE_BASED booking cannot contain time-based location fields");
            }
            double distance = distanceKm(request.pickup().latitude(), request.pickup().longitude(),
                    request.destination().latitude(), request.destination().longitude());
            int speed = option.getRouteAverageSpeedKmh() == null
                    ? 40 : option.getRouteAverageSpeedKmh();
            int minutes = Math.max(1, (int) Math.ceil(distance / speed * 60));
            return new BookingTime(request.requestedPickupTime(),
                    request.requestedPickupTime().plusMinutes(minutes));
        }
        throw new IllegalArgumentException("Service option scheduling model is invalid");
    }

    private Route resolveRoute(
            ServiceOption option, CreateBookingRequest request, Location pickupLocation) {
        if (!"ROUTE_BASED".equals(schedulingModel(option))) return Route.empty();
        double distance = distanceKm(request.pickup().latitude(), request.pickup().longitude(),
                request.destination().latitude(), request.destination().longitude());
        int speed = option.getRouteAverageSpeedKmh() == null ? 40 : option.getRouteAverageSpeedKmh();
        int duration = Math.max(1, (int) Math.ceil(distance / speed * 60));
        return new Route(request.destination().latitude(), request.destination().longitude(),
                request.destination().address().trim(),
                BigDecimal.valueOf(distance).setScale(2, java.math.RoundingMode.HALF_UP), duration);
    }

    @Transactional(readOnly = true)
    public List<BookingResponse> list(Long userId) {
        Customer customer = customerRepository.findByUserId(userId)
                .orElseThrow(() -> new IllegalArgumentException("Complete the customer profile first"));
        return jobRepository.findAllByCustomerIdOrderByCreatedAtDesc(customer.getCustomerId())
                .stream().map(this::response).toList();
    }

    private Map<ServiceCustomField, JsonNode> validateAnswers(
            Long userId, Long serviceTypeId, Long optionId,
            List<CreateBookingRequest.Answer> submitted) {
        Long owner = optionRepository.findByOptionIdAndServiceProviderTypeId(optionId, serviceTypeId)
                .orElseThrow(() -> new ResourceNotFoundException("Active service option not found"))
                .getServiceProviderTypeId();
        Map<Long, ServiceCustomField> definitions = new LinkedHashMap<>();
        customFieldRepository
                .findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
                        owner, "BOOKING_FIELD", "ACTIVE").stream()
                .filter(field -> field.appliesToOptions(Set.of(optionId)))
                .forEach(f -> definitions.put(f.getFieldId(), f));
        customFieldRepository.findSharedForOption(optionId).stream()
                .filter(f -> "BOOKING_FIELD".equals(f.getScope()) && "ACTIVE".equals(f.getStatus())
                        && f.appliesToOptions(Set.of(optionId)))
                .forEach(f -> definitions.put(f.getFieldId(), f));
        List<ServiceCustomField> applicable = List.copyOf(definitions.values());
        Map<Long, ServiceCustomField> byId = new HashMap<>();
        Map<String, ServiceCustomField> byCode = new HashMap<>();
        applicable.forEach(field -> {
            byId.put(field.getFieldId(), field);
            byCode.put(field.getCode(), field);
        });
        Map<ServiceCustomField, JsonNode> answers = new LinkedHashMap<>();
        Set<Long> duplicates = new HashSet<>();
        for (CreateBookingRequest.Answer answer : submitted) {
            if (!duplicates.add(answer.fieldId())) {
                throw new IllegalArgumentException("Booking answers cannot contain duplicate fields");
            }
            ServiceCustomField field = byId.get(answer.fieldId());
            if (field == null) {
                throw new IllegalArgumentException("Booking field is not valid for the selected option");
            }
            validateAnswerValue(userId, field, answer.value());
            answers.put(field, answer.value());
        }
        for (ServiceCustomField field : applicable) {
            if (field.isRequired() && conditionApplies(field, byCode, answers)
                    && !answers.containsKey(field)) {
                throw new IllegalArgumentException(field.getLabel() + " is required");
            }
        }
        return answers;
    }

    private void validateAnswerValue(Long userId, ServiceCustomField field, JsonNode value) {
        if (value == null || value.isNull()
                || value.isTextual() && value.asText().isBlank()) {
            throw new IllegalArgumentException(field.getLabel() + " cannot be empty");
        }
        switch (field.getFieldType()) {
            case "NUMBER" -> require(value.isNumber(), field);
            case "BOOLEAN" -> require(value.isBoolean(), field);
            case "MULTI_SELECT" -> require(value.isArray(), field);
            case "IMAGE_UPLOAD", "DOCUMENT_UPLOAD", "FILE_UPLOAD" -> {
                JsonNode files = value.isArray() ? value : value.get("files");
                require(files != null && files.isArray(), field);
                int minimum = field.getMinimumFiles() == null ? (field.isRequired() ? 1 : 0)
                        : field.getMinimumFiles();
                if (files.size() < minimum
                        || field.getMaximumFiles() != null && files.size() > field.getMaximumFiles()) {
                    throw new IllegalArgumentException(field.getLabel() + " has an invalid file count");
                }
                files.forEach(file -> {
                    JsonNode key = file.isTextual() ? file : file.get("key");
                    if (key == null || !key.isTextual()) {
                        throw new IllegalArgumentException("Uploaded file does not belong to this customer");
                    }
                    var metadata = privateDocuments.inspectCustomerFile(userId, key.asText());
                    if (field.getMaximumFileSizeMb() != null
                            && metadata.size() > field.getMaximumFileSizeMb() * 1024L * 1024L) {
                        throw new IllegalArgumentException("Uploaded file exceeds the configured size limit");
                    }
                    String kind = switch (metadata.contentType()) {
                        case "application/pdf" -> "PDF";
                        case "image/jpeg" -> "JPG";
                        case "image/png" -> "PNG";
                        case "image/webp" -> "WEBP";
                        default -> "UNSUPPORTED";
                    };
                    JsonNode allowedTypes = read(field.getAllowedFileTypesJson());
                    if ("UNSUPPORTED".equals(kind) || "IMAGE_UPLOAD".equals(field.getFieldType()) && "PDF".equals(kind)
                            || allowedTypes != null && !allowedTypes.isEmpty()
                            && java.util.stream.StreamSupport.stream(allowedTypes.spliterator(), false)
                            .noneMatch(t -> kind.equalsIgnoreCase(t.asText()))) {
                        throw new IllegalArgumentException("Uploaded file type is not allowed");
                    }
                });
            }
            default -> require(value.isTextual(), field);
        }
        if (Set.of("SELECT", "MULTI_SELECT").contains(field.getFieldType())) {
            validateAllowedOptions(field, value);
        }
    }

    private void validateAllowedOptions(ServiceCustomField field, JsonNode value) {
        JsonNode configured = read(field.getOptionsJson());
        Set<String> allowed = new HashSet<>();
        if (configured != null) configured.forEach(item -> allowed.add(
                item.isTextual() ? item.asText() : item.path("value").asText()));
        if (field.getFieldType().equals("SELECT") && !allowed.contains(value.asText())) {
            throw new IllegalArgumentException("Invalid option for " + field.getLabel());
        }
        if (field.getFieldType().equals("MULTI_SELECT")) {
            value.forEach(item -> {
                if (!item.isTextual() || !allowed.contains(item.asText())) {
                    throw new IllegalArgumentException("Invalid option for " + field.getLabel());
                }
            });
        }
    }

    private boolean conditionApplies(ServiceCustomField field, Map<String, ServiceCustomField> byCode,
                                     Map<ServiceCustomField, JsonNode> answers) {
        JsonNode condition = read(field.getConditionJson());
        if (condition == null) return true;
        ServiceCustomField parent = byCode.get(condition.path("fieldCode").asText());
        JsonNode actual = parent == null ? null : answers.get(parent);
        if (actual == null) return false;
        JsonNode expected = condition.get("value");
        return "NOT_EQUALS".equals(condition.path("operator").asText("EQUALS"))
                ? !actual.equals(expected) : actual.equals(expected);
    }

    private void saveAnswers(Long jobId, Map<ServiceCustomField, JsonNode> answers) {
        answers.forEach((field, value) -> {
            JobCustomFieldAnswer answer = new JobCustomFieldAnswer();
            answer.setJobId(jobId);
            answer.setFieldId(field.getFieldId());
            answer.setFieldCode(field.getCode());
            answer.setFieldLabel(field.getLabel());
            answer.setFieldVersion(field.getVersion());
            answer.setValueJson(write(value));
            answerRepository.save(answer);
        });
    }

    private Location resolveLocation(ServiceProviderTypeAssignment assignment, ServiceOption option,
                                     String mode, CreateBookingRequest request) {
        if ("ONLINE".equals(mode)) {
            if (request.meetingPoint() != null || request.providerLocationId() != null) {
                throw new IllegalArgumentException("Online bookings cannot contain a physical location");
            }
            return Location.empty();
        }
        if (!option.isLocationEnabled()) {
            throw new IllegalArgumentException("Physical locations are disabled for this option");
        }
        Long locationMarketId = providerMarketRepository.findByServiceProviderIdAndStatus(
                assignment.getServiceProviderId(), "ACTIVE")
                .orElseThrow(() -> new IllegalArgumentException("Provider has no active market")).getMarketId();
        if ("CUSTOMER_TO_PROVIDER".equals(mode)) {
            if (request.providerLocationId() == null || request.meetingPoint() != null) {
                throw new IllegalArgumentException("Select one provider location");
            }
            ServiceProviderServiceArea area = areaRepository.findById(request.providerLocationId())
                    .filter(item -> assignment.getAssignmentId().equals(item.getAssignmentId())
                            && option.getOptionId().equals(item.getOptionId())
                            && mode.equals(item.getDeliveryMode()) && "ACTIVE".equals(item.getStatus())
                            && locationMarketId.equals(item.getMarketId()))
                    .orElseThrow(() -> new IllegalArgumentException("Provider location is invalid"));
            return Location.fromArea(area);
        }
        if ("PROVIDER_TO_CUSTOMER".equals(mode)) {
            BigDecimal customerLatitude;
            BigDecimal customerLongitude;
            if ("ROUTE_BASED".equals(schedulingModel(option))) {
                customerLatitude = request.pickup().latitude();
                customerLongitude = request.pickup().longitude();
            } else if (request.meetingPoint() != null && request.providerLocationId() == null) {
                customerLatitude = request.meetingPoint().latitude();
                customerLongitude = request.meetingPoint().longitude();
            } else {
                throw new IllegalArgumentException("Customer meeting point is required");
            }
            List<ServiceProviderServiceArea> areas = areaRepository
                    .findAllByAssignmentIdAndOptionIdAndDeliveryModeOrderByLocationNameAsc(
                            assignment.getAssignmentId(), option.getOptionId(), mode);
            boolean covered = areas.stream().anyMatch(area -> "ACTIVE".equals(area.getStatus())
                    && locationMarketId.equals(area.getMarketId()) && area.getRadiusKm() != null
                    && distanceKm(area.getLatitude(), area.getLongitude(),
                    customerLatitude, customerLongitude)
                    <= area.getRadiusKm().doubleValue());
            if (!covered) {
                throw new IllegalArgumentException("Meeting point is outside the provider service area");
            }
            return "ROUTE_BASED".equals(schedulingModel(option))
                    ? Location.fromRoutePoint(request.pickup())
                    : Location.fromMeetingPoint(request.meetingPoint());
        }
        throw new IllegalArgumentException("Unsupported delivery mode");
    }

    private List<Long> resolveProviderIds(ServiceOption option, CreateBookingRequest request) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        if (request.providerId() != null) ids.add(request.providerId());
        if (request.providerIds() != null) ids.addAll(request.providerIds());
        if (ids.contains(null)) throw new IllegalArgumentException("Provider IDs cannot contain null");
        String model = fulfillmentModel(option);
        int required = "ONE_CUSTOMER_MANY_PROVIDERS".equals(model)
                ? (option.getRequiredProviderCount() == null ? 2 : option.getRequiredProviderCount()) : 1;
        if (ids.size() != required) {
            throw new IllegalArgumentException("This option requires exactly " + required + " provider(s)");
        }
        return List.copyOf(ids);
    }

    private ServiceProviderTypeAssignment requireApprovedProvider(
            Long providerId, Long serviceTypeId, Long optionId) {
        ServiceOption option = optionRepository.findByOptionIdAndServiceProviderTypeId(optionId, serviceTypeId)
                .orElseThrow(() -> new ResourceNotFoundException("Active service option not found"));
        LinkedHashSet<Long> services = new LinkedHashSet<>();
        services.add(option.getServiceProviderTypeId());
        option.getServiceTypes().stream().map(ServiceTypeOption::getServiceProviderTypeId)
                .sorted().forEach(services::add);
        for (Long id : services) {
            var assignment = assignmentRepository.findByServiceProviderIdAndServiceProviderTypeId(providerId, id)
                    .filter(item -> "ACTIVE".equals(item.getStatus())
                            && "ACTIVE".equals(item.getProviderStatus()) && "ACTIVE".equals(item.getAdminStatus())
                            && "APPROVED".equals(item.getVerificationStatus()));
            if (assignment.isEmpty()) continue;
            if (providerOptionRepository.findByAssignmentIdAndOptionId(assignment.get().getAssignmentId(), optionId)
                    .filter(ProviderServiceOption::canAcceptBookings).isPresent()) {
                return assignment.get();
            }
        }
        throw new IllegalArgumentException("Provider " + providerId + " is not active for this shared service option");
    }

    private void saveProviderAssignments(Long jobId, List<Long> providerIds) {
        providerIds.forEach(providerId -> {
            JobProviderAssignment item = new JobProviderAssignment();
            item.setJobId(jobId);
            item.setServiceProviderId(providerId);
            item.setStatus("ASSIGNED");
            jobProviderRepository.save(item);
        });
    }

    private String fulfillmentModel(ServiceOption option) {
        return option.getFulfillmentModel() == null ? "ONE_TO_ONE" : option.getFulfillmentModel();
    }

    private double distanceKm(BigDecimal lat1, BigDecimal lon1, BigDecimal lat2, BigDecimal lon2) {
        double latitudeDistance = Math.toRadians(lat2.doubleValue() - lat1.doubleValue());
        double longitudeDistance = Math.toRadians(lon2.doubleValue() - lon1.doubleValue());
        double a = Math.sin(latitudeDistance / 2) * Math.sin(latitudeDistance / 2)
                + Math.cos(Math.toRadians(lat1.doubleValue()))
                * Math.cos(Math.toRadians(lat2.doubleValue()))
                * Math.sin(longitudeDistance / 2) * Math.sin(longitudeDistance / 2);
        return 6371.0088 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private BookingResponse response(Job job) {
        Map<String, JsonNode> answers = new LinkedHashMap<>();
        answerRepository.findAllByJobIdOrderByAnswerIdAsc(job.getJobId())
                .forEach(answer -> answers.put(answer.getFieldCode(), read(answer.getValueJson())));
        List<Long> providerIds = jobProviderRepository
                .findAllByJobIdOrderByJobProviderAssignmentIdAsc(job.getJobId())
                .stream().map(JobProviderAssignment::getServiceProviderId).toList();
        if (providerIds.isEmpty() && job.getAssignedServiceProviderId() != null) {
            providerIds = List.of(job.getAssignedServiceProviderId());
        }
        var times = ServiceTimes.of(job, id -> marketRepository.findById(id));
        var market = MarketTime.of(job, id -> marketRepository.findById(id));
        var auto = autoCancel == null ? AutoCancelRules.Info.NONE : autoCancel.info(job);
        return new BookingResponse(job.getJobId(), job.getServiceProviderTypeId(),
                job.getServiceOptionId(), job.getAssignedServiceProviderId(), providerIds,
                job.getDeliveryMode(), job.getSchedulingModel(),
                job.getFulfillmentModel() == null ? "ONE_TO_ONE" : job.getFulfillmentModel(),
                job.getCapacityUsed() == null ? 1 : job.getCapacityUsed(),
                job.getProviderLocationId(), job.getMeetingPointName(), job.getLatitude(),
                job.getLongitude(), job.getStartDatetime(), job.getExpectedEndDatetime(),
                job.getDestinationLatitude(), job.getDestinationLongitude(),
                job.getDestinationAddress(), job.getEstimatedDistanceKm(),
                job.getEstimatedDurationMinutes(), job.getRateId(), job.getCurrencyCode(),
                job.getExpectedAmount(), job.getPaymentMethod(), job.getPaymentStatus(),
                job.getJobStatus(), answers,
                read(job.getPricingSelectionsJson()), read(job.getPricingSnapshotJson()),
                job.getPlatformFeePercentage(),job.getPlatformFee(),job.getProviderEarnings(),
                times.actualStartedAt(), times.actualFinishedAt(), times.completionConfirmedAt(),
                market.marketId(), market.marketTimezone(), market.startUtc(), market.endUtc(),
                auto.autoCancelAt(), auto.autoCancelHold(), auto.cancellation(),
                bookingRequestLookup == null ? null : bookingRequestLookup.findByJobId(job.getJobId())
                        .map(com.jobhub.entity.job.BookingRequest::getRequestId).orElse(null),
                serviceTypeLookup == null || job.getServiceProviderTypeId() == null ? null
                        : serviceTypeLookup.findById(job.getServiceProviderTypeId()).map(t -> t.getName()).orElse(null),
                job.getServiceOptionId() == null ? null
                        : optionRepository.findById(job.getServiceOptionId()).map(ServiceOption::getName).orElse(null));
    }

    static String resolvePaymentMethod(ServiceOption option, String requestedMethod) {
        Set<String> allowed = option.getAllowedPaymentMethods();
        if (allowed == null || allowed.isEmpty()) {
            allowed = Set.of(
                    "CASH", "CARD", "BANK_TRANSFER", "WALLET", "EZ_CASH", "KOKO");
        }
        if (requestedMethod == null || requestedMethod.isBlank()) {
            if (allowed.contains("CASH")) return "CASH";
            throw new IllegalArgumentException(
                    "Select a payment method allowed for this service option");
        }
        String normalized = requestedMethod.trim().toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "_");
        if (!allowed.contains(normalized)) {
            throw new IllegalArgumentException(
                    "Payment method is not allowed for this service option");
        }
        return normalized;
    }

    private void require(boolean valid, ServiceCustomField field) {
        if (!valid) throw new IllegalArgumentException("Invalid value for " + field.getLabel());
    }

    private String schedulingModel(ServiceOption option) {
        return option.getSchedulingModel() == null ? "TIME_BASED" : option.getSchedulingModel();
    }

    private String write(JsonNode value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Invalid booking answer");
        }
    }

    private JsonNode read(String value) {
        if (value == null || value.isBlank()) return null;
        try { return objectMapper.readTree(value); }
        catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored booking answer is invalid");
        }
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private record Location(Long providerLocationId, String name, BigDecimal latitude,
                            BigDecimal longitude, String addressLine1, String addressLine2,
                            String city, String district, String province, String postalCode,
                            String country, String instructions) {
        static Location empty() {
            return new Location(null, null, null, null, null, null, null, null, null, null, null, null);
        }
        static Location fromArea(ServiceProviderServiceArea area) {
            return new Location(area.getServiceAreaId(), area.getLocationName(), area.getLatitude(),
                    area.getLongitude(), null, null, area.getCity(), area.getDistrict(),
                    area.getProvince(), null, area.getCountry(), null);
        }
        static Location fromMeetingPoint(CreateBookingRequest.MeetingPoint point) {
            return new Location(null, point.name().trim(), point.latitude(), point.longitude(),
                    point.addressLine1().trim(), point.addressLine2(), point.city(), point.district(),
                    point.province(), point.postalCode(), point.country(), point.instructions());
        }
        static Location fromRoutePoint(CreateBookingRequest.RoutePoint point) {
            return new Location(null, "Pickup", point.latitude(), point.longitude(),
                    point.address().trim(), null, null, null, null, null, null, null);
        }
    }

    private record BookingTime(java.time.LocalDateTime start, java.time.LocalDateTime end) {}

    private record Route(BigDecimal destinationLatitude, BigDecimal destinationLongitude,
                         String destinationAddress, BigDecimal distanceKm, Integer durationMinutes) {
        static Route empty() { return new Route(null, null, null, null, null); }
    }
}
