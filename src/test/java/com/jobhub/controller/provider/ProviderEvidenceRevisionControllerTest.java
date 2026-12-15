package com.jobhub.controller.provider;

import com.jobhub.controller.admin.AdminProviderEvidenceRevisionController;
import com.jobhub.dto.provider.ProviderEvidenceApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.provider.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProviderEvidenceRevisionControllerTest {
    @Configuration @EnableMethodSecurity static class Config {
        @Bean ProviderEvidenceRevisionService revisions() { return mock(ProviderEvidenceRevisionService.class); }
        @Bean ProviderEvidenceUploadService uploads() { return mock(ProviderEvidenceUploadService.class); }
        @Bean ProviderEvidenceRevisionController provider(ProviderEvidenceRevisionService service,ProviderEvidenceUploadService uploads) { return new ProviderEvidenceRevisionController(service,uploads); }
        @Bean AdminProviderEvidenceRevisionController reviewer(ProviderEvidenceRevisionService service) { return new AdminProviderEvidenceRevisionController(service); }
    }
    AnnotationConfigApplicationContext context;
    @BeforeEach void setup() { context=new AnnotationConfigApplicationContext(Config.class); }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); context.close(); }
    AuthenticatedUser actor(String role) {
        var user=new AuthenticatedUser(42L,"test",null,"ACTIVE",List.of(role));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,"unused",List.of(new SimpleGrantedAuthority("ROLE_"+role)))); return user;
    }
    @Test void pendingHistoryAndUploadsAreProviderOnly() {
        var controller=context.getBean(ProviderEvidenceRevisionController.class);
        for(String role:List.of("CUSTOMER","SUPER_ADMIN","VERIFICATION_ADMIN")) {
            var user=actor(role);
            assertThatThrownBy(() -> controller.get(user,"revision")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> controller.submit(user,"DOCUMENT",1L,"random_key","etag",null)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            assertThatThrownBy(() -> controller.upload(user,"file_key",null)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
        verifyNoInteractions(context.getBean(ProviderEvidenceRevisionService.class),context.getBean(ProviderEvidenceUploadService.class));
    }
    @Test void onlyAuthorizedVerifiersCanReview() {
        var controller=context.getBean(AdminProviderEvidenceRevisionController.class);
        for(String role:List.of("CUSTOMER","SERVICE_PROVIDER","ADMIN")) {
            var user=actor(role);
            assertThatThrownBy(() -> controller.review(user,"revision",new Decision("APPROVED",null))).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
        var user=actor("VERIFICATION_ADMIN"); controller.review(user,"revision",new Decision("APPROVED",null));
        verify(context.getBean(ProviderEvidenceRevisionService.class)).review(42L,"revision",new Decision("APPROVED",null));
    }
    @Test void providerIdentityComesFromTheToken() {
        var user=actor("SERVICE_PROVIDER"); context.getBean(ProviderEvidenceRevisionController.class).get(user,"revision");
        verify(context.getBean(ProviderEvidenceRevisionService.class)).get(42L,"revision");
    }
}
