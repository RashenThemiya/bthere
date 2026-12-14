package com.jobhub.service.auth;

import com.jobhub.exception.InvalidFieldsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class PhoneAuthenticationPolicy {
    @Value("${app.security.phone.allowed-calling-codes:*}") private String callingCodes="*";
    public String validate(String phone) {
        if(phone==null || !phone.matches("^\\+[1-9][0-9]{7,14}$")) invalid("Phone number must use international E.164 format");
        if(!"*".equals(callingCodes.trim()) && Arrays.stream(callingCodes.split(",")).map(String::trim)
                .filter(c -> !c.isEmpty()).noneMatch(c -> phone.startsWith("+"+c))) invalid("Phone country is not enabled");
        return phone;
    }
    private void invalid(String message) { throw new InvalidFieldsException(message,"PHONE_NOT_SUPPORTED",Map.of("phoneNumber",message)); }
}
