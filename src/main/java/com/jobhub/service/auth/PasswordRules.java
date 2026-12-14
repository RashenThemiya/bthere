package com.jobhub.service.auth;

import com.jobhub.exception.InvalidFieldsException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public final class PasswordRules {
    private PasswordRules() {}
    public static void validate(String password,String field) {
        if(password==null || password.isBlank() || password.length()<10 || password.length()>72
                || password.getBytes(StandardCharsets.UTF_8).length>72)
            throw new InvalidFieldsException("Invalid password","VALIDATION_FAILED",
                    Map.of(field,"Use 10–72 characters and at most 72 UTF-8 bytes"));
    }
}
