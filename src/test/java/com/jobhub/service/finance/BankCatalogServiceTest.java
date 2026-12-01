package com.jobhub.service.finance;

import com.jobhub.dto.customer.BankAccountApi.BankInput;
import com.jobhub.entity.finance.Bank;
import com.jobhub.entity.finance.BankBranch;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.repository.finance.BankBranchRepository;
import com.jobhub.repository.finance.BankRepository;
import com.jobhub.service.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BankCatalogServiceTest {
    @Mock BankRepository banks;
    @Mock BankBranchRepository branches;
    @Mock AuditService audit;
    @InjectMocks BankCatalogService service;

    @Test
    @SuppressWarnings("unchecked")
    void importUpsertsByCodeAndReactivates() {
        when(banks.existsById(3L)).thenReturn(true);
        BankBranch same = branch("012", "Kollupitiya", "Colombo 03", "ACTIVE");
        BankBranch renamed = branch("013", "Old name", null, "ACTIVE");
        BankBranch disabled = branch("014", "Wellawatte", "Colombo 06", "DISABLED");
        when(branches.findAllByBankIdOrderByNameAscCodeAsc(3L)).thenReturn(List.of(same, renamed, disabled));

        var result = service.importBranches(1L, 3L, """
                ﻿code,name,city
                012,Kollupitiya,Colombo 03
                013,"Bambalapitiya, Galle Road",Colombo 04

                014,Wellawatte,Colombo 06
                101,Galle Fort,Galle
                """);

        assertThat(result.created()).isEqualTo(1);
        assertThat(result.updated()).isEqualTo(2);
        assertThat(result.unchanged()).isEqualTo(1);
        assertThat(renamed.getName()).isEqualTo("Bambalapitiya, Galle Road");
        assertThat(disabled.getStatus()).isEqualTo("ACTIVE");
        ArgumentCaptor<List<BankBranch>> saved = ArgumentCaptor.forClass(List.class);
        verify(branches).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(BankBranch::getCode).containsExactly("013", "014", "101");
    }

    @Test
    void invalidImportReportsLinesAndSavesNothing() {
        when(banks.existsById(3L)).thenReturn(true);
        var error = catchThrowableOfType(() -> service.importBranches(1L, 3L, "012,Kollupitiya\n12-3,Bad\n012,Again\nonlyone\n"),
                InvalidFieldsException.class);
        assertThat(error.getCode()).isEqualTo("BRANCH_IMPORT_INVALID");
        assertThat(error.getErrors()).containsOnlyKeys("line 2", "line 3", "line 4");
        verify(branches, never()).saveAll(any());
        assertThat(catchThrowableOfType(() -> service.importBranches(1L, 3L, "code,name\n"), InvalidFieldsException.class)
                .getErrors()).containsOnlyKeys("file");
    }

    @Test
    void banksStartDisabledAndIdentityCannotChange() {
        when(banks.findByCountryCodeAndCode("LK", "7056")).thenReturn(Optional.empty());
        when(banks.save(any())).thenAnswer(i -> { Bank b = i.getArgument(0); b.setBankId(3L); return b; });
        var created = service.createBank(1L, new BankInput("lk", "7056", "Commercial Bank of Ceylon", null, null, 10, 10, 1));
        assertThat(created.status()).isEqualTo("DISABLED");
        assertThat(created.countryCode()).isEqualTo("LK");
        assertThat(created.accountNumberMinLength()).isEqualTo(10);

        when(banks.findByCountryCodeAndCode("LK", "7056")).thenReturn(Optional.of(new Bank()));
        assertThatThrownBy(() -> service.createBank(1L, new BankInput("LK", "7056", "Again", null, null, null, null, null)))
                .isInstanceOf(ConflictException.class);
        assertThat(catchThrowableOfType(() -> service.createBank(1L, new BankInput("LK", "7056", "X", "ON", null, 9, 3, null)),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("name", "status", "accountNumberMinLength");

        Bank stored = new Bank(); stored.setBankId(3L); stored.setCountryCode("LK"); stored.setCode("7056"); stored.setName("CB");
        stored.setStatus("DISABLED"); stored.setAccountNumberMinLength(10); stored.setAccountNumberMaxLength(10);
        when(banks.findById(3L)).thenReturn(Optional.of(stored));
        assertThat(catchThrowableOfType(() -> service.updateBank(1L, 3L, new BankInput(null, "7057", null, null, null, null, null, null)),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("code");
        when(banks.save(stored)).thenReturn(stored);
        assertThat(service.updateBank(1L, 3L, new BankInput(null, null, null, "active", null, null, null, null)).status()).isEqualTo("ACTIVE");
    }

    @Test
    void csvLineHandlesQuotes() {
        assertThat(BankCatalogService.parseCsvLine("012,\"Main \"\"A\"\", St\",Colombo"))
                .containsExactly("012", "Main \"A\", St", "Colombo");
    }

    private static BankBranch branch(String code, String name, String city, String status) {
        BankBranch b = new BankBranch();
        b.setBankId(3L); b.setCode(code); b.setName(name); b.setCity(city); b.setStatus(status);
        return b;
    }
}
