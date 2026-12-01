package com.jobhub.exception;

import java.util.Map;

/** 400 with a machine-readable {@code code} and an {@code errors} map of field name to message. */
public class InvalidFieldsException extends InvalidInputException {
    private final Map<String, String> errors;

    public InvalidFieldsException(String message, String code, Map<String, String> errors) {
        super(message, code);
        this.errors = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(errors));
    }

    public Map<String, String> getErrors() {
        return errors;
    }
}
