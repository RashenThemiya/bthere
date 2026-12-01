package com.jobhub.config;

import com.jobhub.entity.finance.Bank;
import com.jobhub.repository.finance.BankRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Seeds Sri Lankan payout banks once, when no LK bank exists yet. Every seeded bank is DISABLED: finance must check
 * each code and name against the current LankaClear/CBSL bank list, load its branches, set account-number lengths and
 * then enable it (PUT /api/v1/admin/banks/{bankId}). Users only ever see ACTIVE banks.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.bootstrap.lk-banks.enabled", havingValue = "true", matchIfMissing = true)
public class BankCatalogBootstrap implements ApplicationRunner {
    static final String COUNTRY = "LK";
    /** Code, name. To be confirmed by finance before enabling. */
    static final List<String[]> BANKS = List.of(
            new String[]{"7010", "Bank of Ceylon"},
            new String[]{"7135", "People's Bank"},
            new String[]{"7056", "Commercial Bank of Ceylon"},
            new String[]{"7083", "Hatton National Bank"},
            new String[]{"7278", "Sampath Bank"},
            new String[]{"7287", "Seylan Bank"},
            new String[]{"7214", "National Development Bank"},
            new String[]{"7162", "Nations Trust Bank"},
            new String[]{"7454", "DFCC Bank"},
            new String[]{"7311", "Pan Asia Banking Corporation"},
            new String[]{"7302", "Union Bank of Colombo"},
            new String[]{"7481", "Cargills Bank"},
            new String[]{"7463", "Amana Bank"},
            new String[]{"7719", "National Savings Bank"},
            new String[]{"7728", "Sanasa Development Bank"},
            new String[]{"7737", "HDFC Bank of Sri Lanka"},
            new String[]{"7755", "Pradeshiya Sanwardhana Bank"},
            new String[]{"7038", "Standard Chartered Bank"},
            new String[]{"7092", "Hongkong and Shanghai Banking Corporation (HSBC)"},
            new String[]{"7047", "Citibank N.A."});

    private final BankRepository banks;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (banks.countByCountryCode(COUNTRY) > 0) return;
        int order = 0;
        for (String[] row : BANKS) {
            Bank bank = new Bank();
            bank.setCountryCode(COUNTRY);
            bank.setCode(row[0]);
            bank.setName(row[1]);
            bank.setStatus("DISABLED");
            bank.setBranchRequired(true);
            bank.setAccountNumberMinLength(6);
            bank.setAccountNumberMaxLength(20);
            bank.setDisplayOrder(order += 10);
            banks.save(bank);
        }
    }
}
