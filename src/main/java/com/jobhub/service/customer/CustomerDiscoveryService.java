package com.jobhub.service.customer;

import com.jobhub.dto.customer.CustomerDiscoveryApi.*;
import com.jobhub.dto.customer.CustomerRequirementsApi.Eligibility;
import com.jobhub.dto.provider.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.provider.*;
import com.jobhub.service.provider.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.math.*;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CustomerDiscoveryService {
    private final CustomerProfileService profiles;
    private final CustomerRequirementsService requirements;
    private final CustomerAvailabilityService availability;
    private final ProviderTypeService types;
    private final ServiceOptionService optionService;
    private final ServiceCustomFieldService fields;
    private final ServiceOptionRepository options;
    private final ServiceProviderTypeAssignmentRepository assignments;
    private final ServiceProviderRepository providers;
    private final ServiceProviderServiceAreaRepository areas;
    private final ProviderServiceLanguageRepository languages;
    private final ProviderServiceSkillRepository skills;
    private final ServiceTypeSkillRepository configuredSkills;
    private final ProviderSearchFields providerSearchFields;
    private final MapMarkerResolver mapMarkerResolver;
    private final com.jobhub.service.market.ServicePricingService pricing;
    private final RatingService ratings;
    private final com.jobhub.service.upload.ProfilePhotoUrls photoUrls;

    public List<ServiceCard> services(Long userId, Long marketId) {
        profiles.get(userId); availability.market(marketId);
        List<ServiceCard> result = new ArrayList<>();
        for (var type : types.listActiveTypes()) {
            // Catching an exception from a transactional collaborator poisons this transaction.
            if (!availability.hasActiveOffering(marketId, type.id())) continue;
            var access = access(requirements.eligibility(userId, type.id(), null));
            if (access.eligibility().eligible() && optionService.list(type.id(), false).stream()
                    .anyMatch(o -> !requirements.eligibility(userId, type.id(), o.optionId()).eligible())) {
                access = new Access("CHECK_OPTION", "SELECT_OPTION", access.eligibility());
            }
            result.add(new ServiceCard(type, access));
        }
        return result;
    }
    public static final int HOME_PREVIEW_MAX = 10;
    /**
     * Home preview: the first unique options in catalog order (service order, then option order). A shared option is
     * shown under the first service in that order that lists it. Ineligible options keep their access status.
     */
    public HomePreview homePreview(Long userId, Long marketId, int limit) {
        if (limit < 1 || limit > HOME_PREVIEW_MAX) throw new IllegalArgumentException("limit must be between 1 and " + HOME_PREVIEW_MAX);
        List<HomePreviewItem> items = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        boolean more = false;
        outer:
        for (var card : services(userId, marketId)) {
            for (var option : options(userId, marketId, card.service().id())) {
                if (!seen.add(option.option().optionId())) continue;
                if (items.size() == limit) { more = true; break outer; }
                items.add(new HomePreviewItem(card.service(), option.option(), option.access()));
            }
        }
        return new HomePreview(marketId, items, more, Instant.now());
    }
    public List<OptionCard> options(Long userId, Long marketId, Long serviceId) {
        profiles.get(userId); availability.requireOffering(marketId, serviceId);
        return optionService.list(serviceId, false).stream().map(o -> new OptionCard(o,
                access(requirements.eligibility(userId, serviceId, o.optionId())))).toList();
    }
    public Context context(Long userId, Long marketId, Long serviceId, Long optionId) {
        return context(userId, marketId, serviceId, optionId, null, null);
    }
    public Context context(Long userId, Long marketId, Long serviceId, Long optionId,
                           BigDecimal pricingLatitude, BigDecimal pricingLongitude) {
        var card = options(userId, marketId, serviceId).stream().filter(o -> optionId.equals(o.option().optionId()))
                .findFirst().orElseThrow(() -> new ResourceNotFoundException("Active service option not found"));
        var publicFields = providerSearchFields.definitions(serviceId, optionId);
        return new Context(marketId, availability.market(marketId).getTimezone(), card,
                fields.schema(serviceId, "BOOKING_FIELD", optionId), List.of("languages", "requiredSkillIds", "providerFilters"),
                !LiveTrackingService.NONE.equals(LiveTrackingService.mode(options.findById(optionId).orElse(null))),
                providerSearchFields.schema(publicFields),
                pricing.pricingFieldIds(marketId, serviceId, optionId, card.option().schedulingModel(),
                        pricingLatitude, pricingLongitude), providerSearchFields.displaySchema(publicFields));
    }
    public Results search(Long userId, Search request) {
        return search(userId, request, null);
    }

    /** Target before pagination so a direct request is not lost behind 100 nearer providers. */
    public Results searchForProvider(Long userId, Search request, Long providerId) {
        return search(userId, request, providerId);
    }

    private Results search(Long userId, Search request, Long targetProviderId) {
        profiles.get(userId);
        availability.requireOffering(request.marketId(), request.serviceTypeId());
        requirements.requireEligible(userId, request.serviceTypeId(), request.optionId());
        var option = options.findByOptionIdAndServiceProviderTypeId(request.optionId(), request.serviceTypeId())
                .filter(o -> o.activeForService(request.serviceTypeId())).orElseThrow(() -> new ResourceNotFoundException("Active option not found"));
        var market = availability.market(request.marketId());
        var publicFields = providerSearchFields.definitions(request.serviceTypeId(), request.optionId());
        providerSearchFields.validate(publicFields, request.providerFilters());
        MapMarker mapMarker = mapMarkerResolver.resolve(request.serviceTypeId(), option, publicFields, request.providerFilters());
        ZoneId zone = ZoneId.of(market.getTimezone());
        String mode = request.deliveryMode().trim().toUpperCase(Locale.ROOT);
        if (!option.getDeliveryModes().contains(mode)) throw new IllegalArgumentException("Delivery mode is not enabled");
        boolean route = "ROUTE_BASED".equals(option.getSchedulingModel());
        OffsetDateTime endAt = request.endAt();
        Point centre = request.location();
        if (route) {
            if (request.pickup() == null || request.destination() == null || endAt != null || centre != null) {
                throw new IllegalArgumentException("Route search requires pickup/destination and no location/endAt");
            }
            centre = request.pickup();
            double distance = CustomerAvailabilityService.distance(centre.latitude(), centre.longitude(),
                    request.destination().latitude(), request.destination().longitude());
            int speed = option.getRouteAverageSpeedKmh() == null ? 40 : option.getRouteAverageSpeedKmh();
            endAt = request.startAt().plusMinutes(Math.max(1, (long) Math.ceil(distance / speed * 60)));
        } else if (request.pickup() != null || request.destination() != null) {
            throw new IllegalArgumentException("Time-based search cannot contain route points");
        }
        if (endAt == null || !request.startAt().isBefore(endAt)
                || Duration.between(request.startAt(), endAt).compareTo(Duration.ofDays(31)) > 0) {
            throw new IllegalArgumentException("Choose a future interval of at most 31 days");
        }
        BookingNoticeService.require(request.startAt().toInstant(), BookingNoticeService.minutes(option));
        if ("ONLINE".equals(mode) && centre != null || !"ONLINE".equals(mode) && centre == null) {
            throw new IllegalArgumentException("Physical searches require location; ONLINE searches do not accept location");
        }
        List<Long> requiredSkills = request.requiredSkillIds() == null ? List.of() : request.requiredSkillIds();
        Set<Long> allowedSkills = new HashSet<>();
        configuredSkills.findAllByServiceProviderTypeIdOrderByNameAsc(option.getServiceProviderTypeId()).forEach(s -> allowedSkills.add(s.getSkillId()));
        if (!allowedSkills.containsAll(requiredSkills)) throw new IllegalArgumentException("Skill is not configured for this service");
        LocalDateTime start = request.startAt().atZoneSameInstant(zone).toLocalDateTime();
        LocalDateTime end = endAt.atZoneSameInstant(zone).toLocalDateTime();
        // Existing booking storage uses market-local LocalDateTime. Reject ambiguous DST
        // intervals until that storage contract can represent repeated/nonexistent hours.
        requireUnambiguous(zone, start, end);
        double radius = request.radiusKm() == null ? 50 : request.radiusKm().doubleValue();
        List<Candidate> candidates = new ArrayList<>();
        for (var assignment : sharedRegistrations(option, request.marketId())) {
            if (targetProviderId != null && !targetProviderId.equals(assignment.getServiceProviderId())) continue;
            if (!availability.qualified(assignment, option, request.marketId()) || !availability.scheduled(assignment, option, start, end)) continue;
            List<String> spoken = languages.findAllByAssignmentIdOrderByLanguageCodeAsc(assignment.getAssignmentId())
                    .stream().map(ProviderServiceLanguage::getLanguageCode).toList();
            if (request.languages() != null && !spoken.containsAll(request.languages())) continue;
            Set<Long> approvedSkills = new HashSet<>();
            skills.findAllByAssignmentId(assignment.getAssignmentId()).stream().filter(s -> "APPROVED".equals(s.getVerificationStatus()))
                    .forEach(s -> approvedSkills.add(s.getSkillId()));
            if (!approvedSkills.containsAll(requiredSkills)) continue;
            var attributes = providerSearchFields.attributes(assignment, publicFields);
            if (!providerSearchFields.matches(attributes, request.providerFilters())) continue;
            var provider = providers.findById(assignment.getServiceProviderId()).orElseThrow();
            // A person holding both roles is never matched with their own booking.
            if (userId != null && userId.equals(provider.getUserId())) continue;
            if ("ONLINE".equals(mode)) {
                int remaining = availability.remaining(assignment, option, null, null, start, end, false);
                if (remaining > 0) candidates.add(candidate(provider, assignment, option, null, null, null, remaining, spoken, attributes, mapMarker));
                continue;
            }
            if (!option.isLocationEnabled()) continue;
            List<ServiceProviderServiceArea> matching = new ArrayList<>();
            for (var area : areas.findAllByAssignmentIdAndOptionIdAndDeliveryModeOrderByLocationNameAsc(
                    assignment.getAssignmentId(), option.getOptionId(), mode)) {
                if (!"ACTIVE".equals(area.getStatus()) || !request.marketId().equals(area.getMarketId())
                        || area.getLatitude() == null || area.getLongitude() == null) continue;
                double distance = CustomerAvailabilityService.distance(centre.latitude(), centre.longitude(), area.getLatitude(), area.getLongitude());
                if (distance > radius || "PROVIDER_TO_CUSTOMER".equals(mode)
                        && (area.getRadiusKm() == null || distance > area.getRadiusKm().doubleValue())) continue;
                matching.add(area);
            }
            Point origin = centre;
            matching.sort(Comparator.comparingDouble(a -> CustomerAvailabilityService.distance(origin.latitude(), origin.longitude(), a.getLatitude(), a.getLongitude())));
            for (var area : matching) {
                boolean fixed = "CUSTOMER_TO_PROVIDER".equals(mode);
                int remaining = availability.remaining(assignment, option, fixed ? area.getServiceAreaId() : null,
                        fixed ? area.getCapacity() : null, start, end, false);
                if (remaining <= 0) continue;
                Point pin = new Point(fixed ? area.getLatitude() : area.getLatitude().setScale(2, RoundingMode.HALF_UP),
                        fixed ? area.getLongitude() : area.getLongitude().setScale(2, RoundingMode.HALF_UP));
                double distance = CustomerAvailabilityService.distance(centre.latitude(), centre.longitude(), pin.latitude(), pin.longitude());
                candidates.add(candidate(provider, assignment, option, fixed ? area.getServiceAreaId() : null, pin,
                        Math.round(distance * 10.0)/10.0, remaining, spoken, attributes, mapMarker));
                if (!fixed) break;
            }
        }
        candidates.sort(Comparator.comparing(Candidate::distanceKm, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Candidate::providerId).thenComparing(Candidate::providerLocationId, Comparator.nullsFirst(Comparator.naturalOrder())));
        int page = request.page() == null ? 0 : request.page(), size = request.pageSize() == null ? 20 : request.pageSize();
        int from = (int) Math.min((long) page * size, candidates.size()), until = Math.min(from + size, candidates.size());
        int count = "ONE_CUSTOMER_MANY_PROVIDERS".equals(option.getFulfillmentModel()) ? option.getRequiredProviderCount() : 1;
        long distinct = candidates.stream().map(Candidate::providerId).distinct().count();
        List<Candidate> pageItems = distinct < count ? List.of() : withOptionRatings(option.getOptionId(), candidates.subList(from, until));
        return new Results(Instant.now(), request.marketId(), zone.getId(), request.startAt(), endAt,
                option.getProviderSelectionMode(), count, distinct < count ? "NO_AVAILABLE_PROVIDERS" : "AVAILABLE",
                candidates.size(), page, size, until < candidates.size(), pageItems);
    }

    /** Adds each provider's rating for this option to the returned page of candidates. */
    private List<Candidate> withOptionRatings(Long optionId, List<Candidate> page) {
        if (page.isEmpty() || ratings == null) return page;
        var summaries = ratings.optionSummaries(optionId, page.stream().map(Candidate::providerId).distinct().toList());
        if (summaries == null || summaries.isEmpty()) return page;
        return page.stream().map(c -> {
            var s = summaries.get(c.providerId());
            return s == null ? c : c.withOptionRating(s.averageRating(), s.totalRatings());
        }).toList();
    }

    private List<ServiceProviderTypeAssignment> sharedRegistrations(ServiceOption option, Long marketId) {
        LinkedHashSet<Long> services = new LinkedHashSet<>();
        services.add(option.getServiceProviderTypeId());
        option.getServiceTypes().stream().map(ServiceTypeOption::getServiceProviderTypeId)
                .sorted().forEach(services::add);
        Map<Long, ServiceProviderTypeAssignment> registrations = new LinkedHashMap<>();
        for (Long serviceId : services) {
            assignments.findAllByServiceProviderTypeId(serviceId).stream()
                    .filter(a -> availability.qualified(a, option, marketId))
                    .forEach(a -> registrations.putIfAbsent(a.getServiceProviderId(), a));
        }
        return List.copyOf(registrations.values());
    }
    public static void requireUnambiguous(ZoneId zone, LocalDateTime start, LocalDateTime end) {
        var transition = zone.getRules().nextTransition(start.atZone(zone).toInstant().minusNanos(1));
        if (zone.getRules().getValidOffsets(start).size() != 1 || zone.getRules().getValidOffsets(end).size() != 1
                || transition != null && transition.getInstant().isBefore(end.atZone(zone).toInstant())) {
            throw new IllegalArgumentException("Intervals crossing timezone transitions are not supported by current booking storage");
        }
    }
    private Candidate candidate(ServiceProvider p, ServiceProviderTypeAssignment a, ServiceOption o, Long location,
                                Point pin, Double distance, int remaining, List<String> spoken,
                                Map<Long, com.fasterxml.jackson.databind.JsonNode> attributes, MapMarker mapMarker) {
        return new Candidate(p.getServiceProviderId(), a.getAssignmentId(), o.getOptionId(), location,
                p.getFirstName() + " " + p.getLastName(), photoUrls.publicUrl(p.getProfilePhoto()), p.getAverageRating(), p.getTotalRatings(),
                pin == null ? "ONLINE" : location != null ? "PUBLIC_SERVICE_LOCATION" : "APPROXIMATE_SERVICE_AREA",
                pin, distance, remaining, spoken, attributes, mapMarker);
    }
    private Access access(Eligibility result) {
        if (result.eligible()) return new Access("ELIGIBLE", "CONTINUE", result);
        if (result.reasons().stream().anyMatch(r -> "MINIMUM_AGE".equals(r.code()))) return new Access("RESTRICTED", "VIEW_REQUIREMENTS", result);
        if (result.reasons().stream().allMatch(r -> "PENDING".equals(r.code()))) return new Access("PENDING_REVIEW", "WAIT_FOR_REVIEW", result);
        if (result.reasons().stream().anyMatch(r -> "REJECTED".equals(r.code()))) return new Access("REJECTED", "COMPLETE_REQUIREMENTS", result);
        return new Access("NEEDS_DETAILS", "COMPLETE_REQUIREMENTS", result);
    }
}
