package com.jobhub.exception;

import java.util.Map;

/** 409 with a machine-readable code and extra fields the client needs to recover (added to the problem body). */
public class DetailedConflictException extends ConflictException {
    private final Map<String, Object> details;

    public DetailedConflictException(String message, String code, Map<String, Object> details) {
        super(message, code);
        this.details = Map.copyOf(details);
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
