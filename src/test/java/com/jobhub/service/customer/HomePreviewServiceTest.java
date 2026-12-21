package com.jobhub.service.customer;

import com.jobhub.dto.customer.CustomerDiscoveryApi.*;
import com.jobhub.dto.provider.ProviderTypeResponse;
import com.jobhub.dto.provider.ServiceOptionResponse;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HomePreviewServiceTest {
    private static ServiceCard svc(long id) {
        var t = mock(ProviderTypeResponse.class); when(t.id()).thenReturn(id); return new ServiceCard(t, null);
    }
    private static OptionCard opt(long id, String status) {
        var o = mock(ServiceOptionResponse.class); when(o.optionId()).thenReturn(id);
        return new OptionCard(o, new Access(status, null, null));
    }
    private CustomerDiscoveryService stubbed() {
        var a = svc(1); var b = svc(2);
        var s = mock(CustomerDiscoveryService.class);
        when(s.homePreview(anyLong(), anyLong(), anyInt())).thenCallRealMethod();
        var first = List.of(opt(10, "AVAILABLE"), opt(11, "DOCUMENTS_REQUIRED"));
        var second = List.of(opt(11, "AVAILABLE"), opt(12, "AVAILABLE"), opt(13, "AVAILABLE"));
        var catalog = List.of(a, b);
        when(s.services(5L, 1L)).thenReturn(catalog);
        when(s.options(5L, 1L, 1L)).thenReturn(first);
        when(s.options(5L, 1L, 2L)).thenReturn(second);
        return s;
    }
    @Test void picksFirstUniqueOptionsInCatalogOrderWithFirstParentAndKeepsIneligible() {
        var out = stubbed().homePreview(5L, 1L, 3);
        assertEquals(List.of(10L, 11L, 12L), out.items().stream().map(i -> i.option().optionId()).toList());
        assertEquals(1L, out.items().get(1).service().id());
        assertEquals("DOCUMENTS_REQUIRED", out.items().get(1).access().status());
        assertTrue(out.hasMore());
    }
    @Test void hasMoreFalseWhenCatalogExhausted() {
        var out = stubbed().homePreview(5L, 1L, 4);
        assertEquals(4, out.items().size());
        assertFalse(out.hasMore());
    }
    @Test void rejectsBadLimit() {
        assertThrows(IllegalArgumentException.class, () -> stubbed().homePreview(5L, 1L, 0));
        assertThrows(IllegalArgumentException.class, () -> stubbed().homePreview(5L, 1L, 11));
    }
}
