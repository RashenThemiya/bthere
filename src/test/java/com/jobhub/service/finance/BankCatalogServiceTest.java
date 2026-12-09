package com.jobhub.service.finance;

import com.jobhub.dto.customer.BankAccountApi.BankInput;
import com.jobhub.dto.customer.BankAccountApi.BranchInput;
import com.jobhub.dto.customer.BankAccountApi.CatalogImportResult;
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

    @Test
    @SuppressWarnings("unchecked")
    void catalogImportCreatesAndUpdatesBanksAndBranchesWithSwift() {
        Bank existing = new Bank();
        existing.setBankId(3L); existing.setCountryCode("LK"); existing.setCode("7056");
        existing.setName("Commercial Bank of Ceylon"); existing.setStatus("DISABLED");
        when(banks.findAllByOrderByCountryCodeAscDisplayOrderAscNameAsc()).thenReturn(List.of(existing));
        when(banks.save(any())).thenAnswer(i -> { Bank b = i.getArgument(0); if (b.getBankId() == null) b.setBankId(9L); return b; });
        BankBranch same = branch("012", "Kollupitiya", null, "ACTIVE");
        same.setSwiftCode("CCEYLKLX");
        when(branches.findAllByBankIdOrderByNameAscCodeAsc(3L)).thenReturn(List.of(same));
        when(branches.findAllByBankIdOrderByNameAscCodeAsc(9L)).thenReturn(List.of());

        var result = service.importCatalog(1L, null, """
                bankName,bankCode,bankActive,branchName,branchCode,swiftCode,branchActive
                Commercial Bank of Ceylon,7056,TRUE,Kollupitiya,012,CCEYLKLX,TRUE
                Commercial Bank of Ceylon,7056,TRUE,Galle Fort,101,cceylklx101,FALSE
                Hatton National Bank,7083,Yes,Head Office,001,,1
                """);

        assertThat(result).isEqualTo(new CatalogImportResult(1, 1, 0, 2, 0, 1));
        verify(banks, never()).save(argThat(b -> !"LK".equals(b.getCountryCode())));
        assertThat(existing.getStatus()).isEqualTo("ACTIVE");
        ArgumentCaptor<List<BankBranch>> saved = ArgumentCaptor.forClass(List.class);
        verify(branches).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(BankBranch::getCode, BankBranch::getSwiftCode, BankBranch::getStatus, BankBranch::getBankId)
                .containsExactly(tuple("101", "CCEYLKLX101", "DISABLED", 3L), tuple("001", null, "ACTIVE", 9L));
    }

    @Test
    void catalogImportUsesCountryColumnPerRow() {
        when(banks.findAllByOrderByCountryCodeAscDisplayOrderAscNameAsc()).thenReturn(List.of());
        when(banks.save(any())).thenAnswer(i -> { Bank b = i.getArgument(0); b.setBankId("LK".equals(b.getCountryCode()) ? 1L : 2L); return b; });
        when(branches.findAllByBankIdOrderByNameAscCodeAsc(any())).thenReturn(List.of());
        var result = service.importCatalog(1L, null, """
                country,bankName,bankCode,bankActive,branchName,branchCode,swiftCode,branchActive
                LK,Bank of Ceylon,7010,TRUE,Head Office,001,BCEYLKLX,TRUE
                in,State Bank of India,7010,TRUE,Mumbai Main,001,SBININBB,TRUE
                ,Bank of Ceylon,7010,TRUE,Kandy,002,,TRUE
                """);
        assertThat(result).isEqualTo(new CatalogImportResult(2, 0, 0, 3, 0, 0));
        ArgumentCaptor<Bank> saved = ArgumentCaptor.forClass(Bank.class);
        verify(banks, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(Bank::getCountryCode, Bank::getName)
                .containsExactly(tuple("LK", "Bank of Ceylon"), tuple("IN", "State Bank of India"));
        assertThat(catchThrowableOfType(() -> service.importCatalog(1L, null,
                "country,bankName,bankCode,bankActive,branchName,branchCode,swiftCode,branchActive\nSRI,B,1,TRUE,M,1,,TRUE\n"),
                InvalidFieldsException.class).getErrors()).containsOnlyKeys("line 2");
    }

    @Test
    @SuppressWarnings("unchecked")
    void catalogImportSupportsBanksWithoutBranchesAndLongCodes() {
        when(banks.findAllByOrderByCountryCodeAscDisplayOrderAscNameAsc()).thenReturn(List.of());
        java.util.concurrent.atomic.AtomicLong ids = new java.util.concurrent.atomic.AtomicLong();
        when(banks.save(any())).thenAnswer(i -> { Bank b = i.getArgument(0); b.setBankId(ids.incrementAndGet()); return b; });
        when(branches.findAllByBankIdOrderByNameAscCodeAsc(any())).thenReturn(List.of());
        // Only the three bank columns are required; branch columns may be missing or empty.
        var result = service.importCatalog(1L, null, """
                country,bankName,bankCode,bankActive,branchName,branchCode,swiftCode,branchActive
                DE,Deutsche Bank,DEUT,TRUE,,,DEUTDEFF,
                IN,State Bank of India,SBIN,TRUE,Mumbai Main,SBIN0000300,SBININBB104,
                """);
        assertThat(result).isEqualTo(new CatalogImportResult(2, 0, 0, 1, 0, 0));
        ArgumentCaptor<Bank> saved = ArgumentCaptor.forClass(Bank.class);
        verify(banks, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(Bank::getCountryCode, Bank::isBranchRequired, Bank::getSwiftCode)
                .containsExactly(tuple("DE", false, "DEUTDEFF"), tuple("IN", true, null));
        ArgumentCaptor<List<BankBranch>> branchesSaved = ArgumentCaptor.forClass(List.class);
        verify(branches).saveAll(branchesSaved.capture());
        assertThat(branchesSaved.getValue()).extracting(BankBranch::getCode, BankBranch::getStatus)
                .containsExactly(tuple("SBIN0000300", "ACTIVE"));

        assertThat(service.importCatalog(1L, "GB", "bankName,bankCode,bankActive\nBarclays,BARC,TRUE\n").banksCreated()).isEqualTo(1);
    }

    @Test
    void catalogImportRejectsBadHeaderAndRows() {
        assertThat(catchThrowableOfType(() -> service.importCatalog(1L, "LK", "bankName,bankCode\nX,1\n"), InvalidFieldsException.class)
                .getErrors().get("header")).contains("bankactive");
        var error = catchThrowableOfType(() -> service.importCatalog(1L, "LK", """
                bankName,bankCode,bankActive,branchName,branchCode,swiftCode,branchActive
                Bank A,7001,maybe,Main,001,,TRUE
                Bank A,7001,TRUE,Main,002,BAD,TRUE
                Bank A,7001,TRUE,Main,003,,TRUE
                Bank A renamed,7001,TRUE,Other,004,,TRUE
                """), InvalidFieldsException.class);
        assertThat(error.getCode()).isEqualTo("BANK_IMPORT_INVALID");
        assertThat(error.getErrors()).containsOnlyKeys("line 2", "line 3", "line 5");
        verify(banks, never()).save(any());
        verify(branches, never()).saveAll(any());
    }

    @Test
    void branchSwiftCodeIsValidatedAndClearable() {
        BankBranch branch = branch("012", "Kollupitiya", null, "ACTIVE");
        branch.setBranchId(5L);
        when(branches.findById(5L)).thenReturn(Optional.of(branch));
        when(branches.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(service.updateBranch(1L, 3L, 5L, new BranchInput(null, null, null, null, "ceyblklx")).swiftCode()).isEqualTo("CEYBLKLX");
        assertThat(catchThrowableOfType(() -> service.updateBranch(1L, 3L, 5L, new BranchInput(null, null, null, null, "12")),
                InvalidFieldsException.class).getErrors()).containsKey("swiftCode");
        assertThat(service.updateBranch(1L, 3L, 5L, new BranchInput(null, null, null, null, "")).swiftCode()).isNull();
    }

    private static BankBranch branch(String code, String name, String city, String status) {
        BankBranch b = new BankBranch();
        b.setBankId(3L); b.setCode(code); b.setName(name); b.setCity(city); b.setStatus(status);
        return b;
    }
}
