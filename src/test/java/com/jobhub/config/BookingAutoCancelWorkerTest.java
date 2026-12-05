package com.jobhub.config;

import com.jobhub.service.customer.AutoCancelLeaseService;
import com.jobhub.service.customer.AutoCancelRules;
import com.jobhub.service.customer.BookingAutoCancelService;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingAutoCancelWorkerTest {
    @Test void failedCancellationKeepsItsLeaseAndOtherInstancesSkipIt() {
        var service=mock(BookingAutoCancelService.class);
        var rules=mock(AutoCancelRules.class);
        var leases=mock(AutoCancelLeaseService.class);
        when(rules.enabled()).thenReturn(true);
        when(service.candidates()).thenReturn(List.of(1L));
        when(leases.claim(eq(1L),any(Instant.class),any(Instant.class))).thenReturn(true,false);
        when(service.cancelIfDue(1L)).thenThrow(new IllegalStateException("retry"));
        var first=new BookingAutoCancelWorker(service,rules,leases);
        var second=new BookingAutoCancelWorker(service,rules,leases);
        first.scan();second.scan();
        verify(service,times(1)).cancelIfDue(1L);
        verify(leases,never()).release(anyLong(),any());
    }

    @Test void successfulCheckReleasesItsLease() {
        var service=mock(BookingAutoCancelService.class);
        var rules=mock(AutoCancelRules.class);
        var leases=mock(AutoCancelLeaseService.class);
        when(rules.enabled()).thenReturn(true);
        when(service.candidates()).thenReturn(List.of(1L));
        when(leases.claim(eq(1L),any(),any())).thenReturn(true);
        new BookingAutoCancelWorker(service,rules,leases).scan();
        verify(leases).release(eq(1L),any());
    }
}
