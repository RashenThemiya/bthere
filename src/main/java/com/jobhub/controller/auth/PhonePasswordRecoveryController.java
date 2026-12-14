package com.jobhub.controller.auth;

import com.jobhub.dto.auth.PhoneCredentialsApi.*;
import com.jobhub.dto.customer.ContactChangeApi.CodeSent;
import com.jobhub.service.auth.PhonePasswordRecoveryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/auth/password/phone")
public class PhonePasswordRecoveryController {
    private final PhonePasswordRecoveryService service;
    @PostMapping("/request") @ResponseStatus(HttpStatus.ACCEPTED)
    public CodeSent request(@Valid @RequestBody Phone in,HttpServletRequest request) { return service.request(in,request.getRemoteAddr()); }
    @PostMapping("/verify")
    public Authorization verify(@Valid @RequestBody Verify in,HttpServletRequest request) { return service.verify(in,request.getRemoteAddr()); }
    @PostMapping("/reset")
    public ResetResult reset(@Valid @RequestBody Reset in) { return service.reset(in); }
}
