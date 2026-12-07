package com.jobhub.dto.provider;

import java.util.Locale;
import java.util.Set;

/**
 * Presentation-only camera/crop guidance for a document type or part. Advisory: nothing in eligibility,
 * submission validation, review or approval reads it. Clients treat an unknown guideType as FREE.
 */
public record DocumentCaptureConfig(
        String guideType,
        String preferredOrientation,
        Double suggestedAspectRatio,
        Boolean allowFreeCrop
) {
    public static final Set<String> GUIDE_TYPES = Set.of("ID_CARD", "DOCUMENT", "FULL_PAGE", "PORTRAIT", "FREE");
    public static final Set<String> ORIENTATIONS = Set.of("LANDSCAPE", "PORTRAIT", "ANY");

    /** Validates and fills defaults (orientation ANY, free crop allowed); null stays null. */
    public static DocumentCaptureConfig normalize(DocumentCaptureConfig value) {
        if (value == null) return null;
        String guide = upper(value.guideType());
        if (guide == null || !GUIDE_TYPES.contains(guide)) {
            throw new IllegalArgumentException("captureConfig.guideType must be one of ID_CARD, DOCUMENT, FULL_PAGE, PORTRAIT or FREE");
        }
        String orientation = upper(value.preferredOrientation());
        if (orientation == null) orientation = "ANY";
        if (!ORIENTATIONS.contains(orientation)) {
            throw new IllegalArgumentException("captureConfig.preferredOrientation must be LANDSCAPE, PORTRAIT or ANY");
        }
        Double ratio = value.suggestedAspectRatio();
        if (ratio != null && (ratio.isNaN() || ratio < 0.2 || ratio > 5)) {
            throw new IllegalArgumentException("captureConfig.suggestedAspectRatio must be between 0.2 and 5 (width / height)");
        }
        return new DocumentCaptureConfig(guide, orientation, ratio,
                value.allowFreeCrop() == null || value.allowFreeCrop());
    }

    private static String upper(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}
