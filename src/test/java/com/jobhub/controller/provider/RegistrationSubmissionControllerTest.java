package com.jobhub.controller.provider;

import com.jobhub.dto.provider.RegistrationSubmissionApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.RegistrationSubmissionService;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.mock.web.MockMultipartFile;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RegistrationSubmissionControllerTest {
    @Configuration @EnableMethodSecurity static class Config {
        @Bean RegistrationSubmissionService service() { return mock(RegistrationSubmissionService.class); }
        @Bean RegistrationSubmissionController controller(RegistrationSubmissionService service) { return new RegistrationSubmissionController(service); }
    }
    AnnotationConfigApplicationContext context;
    RegistrationSubmissionController controller;
    RegistrationSubmissionService service;
    @BeforeEach void setup() {
        context=new AnnotationConfigApplicationContext(Config.class);
        controller=context.getBean(RegistrationSubmissionController.class);
        service=context.getBean(RegistrationSubmissionService.class);
    }
    @AfterEach void close() { SecurityContextHolder.clearContext(); context.close(); }
    AuthenticatedUser actor(String role) {
        var actor=new AuthenticatedUser(42L,"provider","provider@example.test","ACTIVE",List.of(role));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(actor,"unused",List.of(new SimpleGrantedAuthority("ROLE_"+role))));
        return actor;
    }
    @Test void onlyProviderRoleCanUseEverySubmissionOperation() {
        for(String role:List.of("CUSTOMER","SUPER_ADMIN","VERIFICATION_ADMIN")) {
            var actor=actor(role);
            assertThatThrownBy(() -> controller.begin(actor,"test_key",null)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> controller.get(actor,"id")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> controller.byKey(actor,"test_key")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> controller.upload(actor,"id","file_key",new MockMultipartFile("file",new byte[]{1}))).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> controller.submit(actor,"id",null)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
        verifyNoInteractions(service);
    }
    @Test void providerIdentityAlwaysComesFromTheAuthenticatedPrincipal() {
        var actor=actor("SERVICE_PROVIDER"); var begin=new Begin(5L,List.of(12L),false);
        controller.begin(actor,"test_key",begin); controller.get(actor,"id"); controller.byKey(actor,"test_key");
        verify(service).begin(42L,"test_key",begin); verify(service).get(42L,"id"); verify(service).byKey(42L,"test_key");
    }
    @Test void anonymousRequestsCannotAccessReceipts() {
        assertThatThrownBy(() -> controller.get(null,"id")).isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(service);
    }
}
