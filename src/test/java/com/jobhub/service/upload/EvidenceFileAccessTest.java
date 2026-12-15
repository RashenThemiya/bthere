package com.jobhub.service.upload;
import com.jobhub.security.AuthenticatedUser;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EvidenceFileAccessTest {
    @Test void unrelatedCustomersProvidersAndNonVerifierAdminsCannotObtainReplacementFileUrls() {
        var client=mock(software.amazon.awssdk.services.s3.S3Client.class);
        var signer=mock(software.amazon.awssdk.services.s3.presigner.S3Presigner.class);
        var storage=new S3PrivateDocumentService(client,signer);
        org.springframework.test.util.ReflectionTestUtils.setField(storage,"bucket","private-test");
        String key="providers/42/documents/revisions/00000000-0000-0000-0000-000000000001/00000000-0000-0000-0000-000000000001.pdf";
        for(String role:List.of("CUSTOMER","SERVICE_PROVIDER","FINANCE_ADMIN","ADMIN")) {
            var user=new AuthenticatedUser(7L,"other",null,"ACTIVE",List.of(role));
            assertThatThrownBy(() -> storage.createViewUrl(user,key)).isInstanceOf(IllegalArgumentException.class).hasMessage("You cannot access this file");
        }
        verifyNoInteractions(client,signer);
    }
    @Test void ownerAndVerifiersCanViewReplacementProofAndLegacyAdminAccessIsPreserved() throws Exception {
        var client=mock(software.amazon.awssdk.services.s3.S3Client.class);
        var signer=mock(software.amazon.awssdk.services.s3.presigner.S3Presigner.class);
        var signed=mock(software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest.class);
        when(signed.url()).thenReturn(java.net.URI.create("https://private-test.invalid/view").toURL());
        when(signer.presignGetObject(any(software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest.class))).thenReturn(signed);
        var storage=new S3PrivateDocumentService(client,signer);
        org.springframework.test.util.ReflectionTestUtils.setField(storage,"bucket","private-test");
        String key="providers/42/documents/revisions/00000000-0000-0000-0000-000000000001/00000000-0000-0000-0000-000000000001.pdf";
        var owner=new AuthenticatedUser(42L,"owner",null,"ACTIVE",List.of("SERVICE_PROVIDER"));
        assertThat(storage.createViewUrl(owner,key).key()).isEqualTo(key);
        for(String role:List.of("SUPER_ADMIN","VERIFICATION_ADMIN")) {
            var verifier=new AuthenticatedUser(7L,"verifier",null,"ACTIVE",List.of(role));
            assertThat(storage.createViewUrl(verifier,key).url()).isEqualTo("https://private-test.invalid/view");
        }
        var legacyAdmin=new AuthenticatedUser(7L,"finance",null,"ACTIVE",List.of("FINANCE_ADMIN"));
        assertThat(storage.createViewUrl(legacyAdmin,"providers/42/documents/legacy.pdf").url()).isEqualTo("https://private-test.invalid/view");
        verifyNoInteractions(client);
    }
}
