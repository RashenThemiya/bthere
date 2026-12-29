package com.jobhub.service.finance;

import com.jobhub.dto.customer.BankAccountApi.*;
import com.jobhub.entity.finance.Bank;
import com.jobhub.entity.finance.BankBranch;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.finance.BankBranchRepository;
import com.jobhub.repository.finance.BankRepository;
import com.jobhub.service.audit.AuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;

/** Admin-managed payout bank and branch catalog (SUPER_ADMIN / FINANCE_ADMIN). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BankCatalogService {
    static final int MAX_IMPORT_ROWS = 5000;
    static final int MAX_REPORTED_ERRORS = 50;
    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9]{1,20}");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");
    private static final Pattern SWIFT = Pattern.compile("[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?");
    /** Required sheet columns; country, branchName, branchCode, swiftCode, branchActive and city are optional. */
    static final List<String> CATALOG_COLUMNS = List.of("bankname", "bankcode", "bankactive");
    static final int DEFAULT_MIN_LENGTH = 6, DEFAULT_MAX_LENGTH = 20, LOWEST_LENGTH = 4, HIGHEST_LENGTH = 34;

    private final BankRepository banks;
    private final BankBranchRepository branches;
    private final AuditService audit;

    public List<BankView> banks(String countryCode) {
        List<Bank> list = countryCode == null || countryCode.isBlank()
                ? banks.findAllByOrderByCountryCodeAscDisplayOrderAscNameAsc()
                : banks.findAllByCountryCodeOrderByDisplayOrderAscNameAsc(countryCode.trim().toUpperCase(Locale.ROOT));
        Map<Long, Long> counts = new HashMap<>();
        if (!list.isEmpty()) {
            for (Object[] row : branches.countActiveByBank(list.stream().map(Bank::getBankId).toList())) {
                counts.put((Long) row[0], ((Number) row[1]).longValue());
            }
        }
        return list.stream().map(b -> view(b, counts.getOrDefault(b.getBankId(), 0L))).toList();
    }

    @Transactional
    public BankView createBank(Long adminId, BankInput input) {
        Map<String, String> errors = new LinkedHashMap<>();
        String country = input == null || input.countryCode() == null ? "" : input.countryCode().trim().toUpperCase(Locale.ROOT);
        String code = input == null || input.code() == null ? "" : input.code().trim();
        if (!COUNTRY.matcher(country).matches()) errors.put("countryCode", "Use a 2-letter country code, e.g. LK");
        if (!CODE.matcher(code).matches()) errors.put("code", "Use 1-20 letters or digits");
        Bank bank = new Bank();
        bank.setCountryCode(country);
        bank.setCode(code);
        apply(bank, input, errors, true);
        if (!errors.isEmpty()) throw invalid("Check the bank fields", errors);
        if (banks.findByCountryCodeAndCode(country, code).isPresent()) {
            throw new ConflictException("A bank with this code already exists in " + country, "BANK_CODE_EXISTS");
        }
        bank = banks.save(bank);
        audit.record(adminId, "BANK_CREATED", "BANK", bank.getBankId(), null, view(bank, 0));
        return view(bank, 0);
    }

    /** countryCode and code identify the bank in stored accounts, so they cannot change. */
    @Transactional
    public BankView updateBank(Long adminId, Long bankId, BankInput input) {
        Bank bank = banks.findById(bankId).orElseThrow(() -> new ResourceNotFoundException("Bank not found"));
        Map<String, String> errors = new LinkedHashMap<>();
        if (input != null && input.countryCode() != null && !bank.getCountryCode().equalsIgnoreCase(input.countryCode().trim()))
            errors.put("countryCode", "countryCode cannot change; create a new bank instead");
        if (input != null && input.code() != null && !bank.getCode().equals(input.code().trim()))
            errors.put("code", "code cannot change; create a new bank instead");
        BankView before = view(bank, 0);
        apply(bank, input, errors, false);
        if (!errors.isEmpty()) throw invalid("Check the bank fields", errors);
        bank = banks.save(bank);
        audit.record(adminId, "BANK_UPDATED", "BANK", bankId, before, view(bank, 0));
        return view(bank, 0);
    }

    public List<BranchView> branches(Long bankId) {
        requireBank(bankId);
        return branches.findAllByBankIdOrderByNameAscCodeAsc(bankId).stream().map(BankCatalogService::view).toList();
    }

    @Transactional
    public BranchView createBranch(Long adminId, Long bankId, BranchInput input) {
        requireBank(bankId);
        Map<String, String> errors = new LinkedHashMap<>();
        String code = input == null || input.code() == null ? "" : input.code().trim().toUpperCase(Locale.ROOT);
        if (!CODE.matcher(code).matches()) errors.put("code", "Use 1-20 letters or digits");
        BankBranch branch = new BankBranch();
        branch.setBankId(bankId);
        branch.setCode(code);
        apply(branch, input, errors, true);
        if (!errors.isEmpty()) throw invalid("Check the branch fields", errors);
        boolean exists = branches.findAllByBankIdOrderByNameAscCodeAsc(bankId).stream().anyMatch(b -> b.getCode().equals(code));
        if (exists) throw new ConflictException("A branch with this code already exists for this bank", "BRANCH_CODE_EXISTS");
        branch = branches.save(branch);
        audit.record(adminId, "BANK_BRANCH_CREATED", "BANK_BRANCH", branch.getBranchId(), null, view(branch));
        return view(branch);
    }

    @Transactional
    public BranchView updateBranch(Long adminId, Long bankId, Long branchId, BranchInput input) {
        BankBranch branch = branches.findById(branchId).filter(b -> b.getBankId().equals(bankId))
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found"));
        Map<String, String> errors = new LinkedHashMap<>();
        if (input != null && input.code() != null && !branch.getCode().equalsIgnoreCase(input.code().trim()))
            errors.put("code", "code cannot change; create a new branch instead");
        BranchView before = view(branch);
        apply(branch, input, errors, false);
        if (!errors.isEmpty()) throw invalid("Check the branch fields", errors);
        branch = branches.save(branch);
        audit.record(adminId, "BANK_BRANCH_UPDATED", "BANK_BRANCH", branchId, before, view(branch));
        return view(branch);
    }

    /**
     * CSV rows code,name[,city] (optional header). Upserts by code: new codes are created, existing ones updated and
     * re-activated. Branches missing from the file are not touched. Any invalid row rejects the whole file.
     */
    @Transactional
    public ImportResult importBranches(Long adminId, Long bankId, String csv) {
        requireBank(bankId);
        List<String[]> rows = new ArrayList<>();
        Map<String, String> errors = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        String[] lines = (csv == null ? "" : csv.replace("﻿", "")).split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank()) continue;
            List<String> cells = parseCsvLine(line);
            if (rows.isEmpty() && errors.isEmpty() && !cells.isEmpty() && "code".equalsIgnoreCase(cells.get(0).trim())) continue;
            String key = "line " + (i + 1);
            if (cells.size() < 2 || cells.size() > 3) { errors.put(key, "Expected code,name[,city]"); continue; }
            String code = cells.get(0).trim().toUpperCase(Locale.ROOT);
            String name = cells.get(1).trim();
            String city = cells.size() == 3 ? cells.get(2).trim() : "";
            if (!CODE.matcher(code).matches()) errors.put(key, "code must be 1-20 letters or digits");
            else if (name.isEmpty() || name.length() > 150) errors.put(key, "name must be 1-150 characters");
            else if (city.length() > 100) errors.put(key, "city must be at most 100 characters");
            else if (!seen.add(code)) errors.put(key, "Duplicate code " + code + " in this file");
            else rows.add(new String[]{code, name, city.isEmpty() ? null : city});
            if (errors.size() >= MAX_REPORTED_ERRORS) break;
        }
        if (rows.size() > MAX_IMPORT_ROWS) errors.put("file", "At most " + MAX_IMPORT_ROWS + " branches per file");
        if (rows.isEmpty() && errors.isEmpty()) errors.put("file", "The file has no branch rows");
        if (!errors.isEmpty()) throw invalid("The branch file has invalid rows; nothing was imported", errors, "BRANCH_IMPORT_INVALID");

        Map<String, BankBranch> existing = new HashMap<>();
        branches.findAllByBankIdOrderByNameAscCodeAsc(bankId).forEach(b -> existing.put(b.getCode().toUpperCase(Locale.ROOT), b));
        int created = 0, updated = 0, unchanged = 0;
        List<BankBranch> changed = new ArrayList<>();
        for (String[] row : rows) {
            BankBranch branch = existing.get(row[0]);
            if (branch == null) {
                branch = new BankBranch();
                branch.setBankId(bankId);
                branch.setCode(row[0]);
                created++;
            } else if (row[1].equals(branch.getName()) && Objects.equals(row[2], branch.getCity())
                    && "ACTIVE".equals(branch.getStatus())) {
                unchanged++;
                continue;
            } else {
                updated++;
            }
            branch.setName(row[1]);
            branch.setCity(row[2]);
            branch.setStatus("ACTIVE");
            changed.add(branch);
        }
        branches.saveAll(changed);
        ImportResult result = new ImportResult(created, updated, unchanged);
        audit.record(adminId, "BANK_BRANCHES_IMPORTED", "BANK", bankId, null, result);
        return result;
    }

    /**
     * Bank catalog from the bank sheet. Header row required, in any order:
     * bankName, bankCode, bankActive, branchName, branchCode, swiftCode, branchActive; optional country (or
     * countryCode, 2 letters, per row; empty uses the countryCode parameter, default LK) and city.
     * Active columns take TRUE/FALSE, YES/NO, 1/0 or ACTIVE/DISABLED. Banks are matched by bankCode, branches by
     * bankCode + branchCode; new ones are created, changed ones updated. Banks and branches missing from the file
     * are not touched. Any invalid row rejects the whole file.
     */
    @Transactional
    public CatalogImportResult importCatalog(Long adminId, String countryCode, String csv) {
        String country = countryCode == null || countryCode.isBlank() ? "LK" : countryCode.trim().toUpperCase(Locale.ROOT);
        Map<String, String> errors = new LinkedHashMap<>();
        if (!COUNTRY.matcher(country).matches()) throw invalid("Check the country", Map.of("countryCode", "Use a 2-letter country code, e.g. LK"));
        String[] lines = (csv == null ? "" : csv.replace("\uFEFF", "")).split("\\r?\\n");
        Map<String, Integer> column = null;
        record BankRow(String country, String code, String name, String status) {}
        record BranchRow(String bankKey, String code, String name, String city, String swift, String status) {}
        Map<String, BankRow> bankRows = new LinkedHashMap<>();
        Map<String, String> bankSwift = new HashMap<>();
        Set<String> withBranches = new HashSet<>();
        List<BranchRow> branchRows = new ArrayList<>();
        Set<String> seenBranches = new HashSet<>();
        int dataRows = 0;
        for (int i = 0; i < lines.length && errors.size() < MAX_REPORTED_ERRORS; i++) {
            if (lines[i].isBlank()) continue;
            List<String> cells = parseCsvLine(lines[i]);
            String key = "line " + (i + 1);
            if (column == null) {
                Map<String, Integer> header = new HashMap<>();
                for (int c = 0; c < cells.size(); c++) header.put(cells.get(c).trim().replaceAll("[\\s_]", "").toLowerCase(Locale.ROOT), c);
                List<String> missing = CATALOG_COLUMNS.stream().filter(name -> !header.containsKey(name)).toList();
                column = header;
                if (!missing.isEmpty()) throw invalid("The bank file header is missing columns; nothing was imported",
                        Map.of("header", "Missing: " + String.join(", ", missing)), "BANK_IMPORT_INVALID");
                continue;
            }
            dataRows++;
            Map<String, Integer> col = column;
            java.util.function.Function<String, String> cell = name -> {
                Integer index = col.get(name);
                return index == null || index >= cells.size() ? "" : cells.get(index).trim();
            };
            String rowCountry = cell.apply("countrycode");
            if (rowCountry.isEmpty()) rowCountry = cell.apply("country");
            rowCountry = rowCountry.isEmpty() ? country : rowCountry.toUpperCase(Locale.ROOT);
            String bankCode = cell.apply("bankcode").toUpperCase(Locale.ROOT), bankName = cell.apply("bankname");
            String bankKey = rowCountry + "/" + bankCode;
            String branchCode = cell.apply("branchcode").toUpperCase(Locale.ROOT), branchName = cell.apply("branchname");
            String swift = cell.apply("swiftcode").toUpperCase(Locale.ROOT), city = cell.apply("city");
            String branchActive = cell.apply("branchactive");
            String bankStatus = active(cell.apply("bankactive")), branchStatus = branchActive.isEmpty() ? "ACTIVE" : active(branchActive);
            boolean branchRow = !branchCode.isEmpty() || !branchName.isEmpty();
            if (!COUNTRY.matcher(rowCountry).matches()) errors.put(key, "country must be a 2-letter code, e.g. LK");
            else if (!CODE.matcher(bankCode).matches()) errors.put(key, "bankCode must be 1-20 letters or digits");
            else if (bankName.length() < 2 || bankName.length() > 100) errors.put(key, "bankName must be 2-100 characters");
            else if (bankStatus == null) errors.put(key, "bankActive must be TRUE or FALSE");
            else if (!swift.isEmpty() && !SWIFT.matcher(swift).matches()) errors.put(key, "swiftCode must be 8 or 11 letters or digits");
            else if (branchRow && !CODE.matcher(branchCode).matches()) errors.put(key, "branchCode must be 1-20 letters or digits");
            else if (branchRow && (branchName.isEmpty() || branchName.length() > 150)) errors.put(key, "branchName must be 1-150 characters");
            else if (branchRow && branchStatus == null) errors.put(key, "branchActive must be TRUE or FALSE");
            else if (city.length() > 100) errors.put(key, "city must be at most 100 characters");
            else if (branchRow && !seenBranches.add(bankKey + "/" + branchCode)) errors.put(key, "Duplicate branch " + branchCode + " of bank " + bankKey);
            else if (!branchRow && bankSwift.containsKey(bankKey)) errors.put(key, "Bank " + bankKey + " appears twice without a branch");
            else {
                BankRow previous = bankRows.putIfAbsent(bankKey, new BankRow(rowCountry, bankCode, bankName, bankStatus));
                if (previous != null && (!previous.name().equals(bankName) || !previous.status().equals(bankStatus)))
                    errors.put(key, "Bank " + bankKey + " has a different bankName or bankActive on an earlier row");
                else if (branchRow) {
                    withBranches.add(bankKey);
                    branchRows.add(new BranchRow(bankKey, branchCode, branchName, city.isEmpty() ? null : city,
                            swift.isEmpty() ? null : swift, branchStatus));
                } else bankSwift.put(bankKey, swift);
            }
        }
        if (dataRows > MAX_IMPORT_ROWS) errors.put("file", "At most " + MAX_IMPORT_ROWS + " rows per file");
        if (bankRows.isEmpty() && errors.isEmpty()) errors.put("file", "The file has no bank rows");
        if (!errors.isEmpty()) throw invalid("The bank file has invalid rows; nothing was imported", errors, "BANK_IMPORT_INVALID");

        int banksCreated = 0, banksUpdated = 0, banksUnchanged = 0, created = 0, updated = 0, unchanged = 0;
        Map<String, Bank> byCode = new HashMap<>();
        banks.findAllByOrderByCountryCodeAscDisplayOrderAscNameAsc().forEach(b -> byCode.put(b.getCountryCode() + "/" + b.getCode(), b));
        for (BankRow row : bankRows.values()) {
            String bankKey = row.country() + "/" + row.code();
            Bank bank = byCode.get(bankKey);
            if (bank == null) {
                bank = new Bank();
                bank.setCountryCode(row.country());
                bank.setCode(row.code());
                bank.setAccountNumberMinLength(DEFAULT_MIN_LENGTH);
                bank.setAccountNumberMaxLength(DEFAULT_MAX_LENGTH);
                // A bank listed without branches (most of Europe, the US) does not ask users for a branch.
                bank.setBranchRequired(withBranches.contains(bankKey));
                banksCreated++;
            } else if (row.name().equals(bank.getName()) && row.status().equals(bank.getStatus())
                    && (!bankSwift.containsKey(bankKey) || Objects.equals(emptyToNull(bankSwift.get(bankKey)), bank.getSwiftCode()))) {
                banksUnchanged++;
                continue;
            } else banksUpdated++;
            bank.setName(row.name());
            bank.setStatus(row.status());
            if (bankSwift.containsKey(bankKey)) bank.setSwiftCode(emptyToNull(bankSwift.get(bankKey)));
            byCode.put(bankKey, banks.save(bank));
        }
        Map<Long, Map<String, BankBranch>> existing = new HashMap<>();
        List<BankBranch> changed = new ArrayList<>();
        for (BranchRow row : branchRows) {
            Long bankId = byCode.get(row.bankKey()).getBankId();
            Map<String, BankBranch> current = existing.computeIfAbsent(bankId, id -> {
                Map<String, BankBranch> map = new HashMap<>();
                branches.findAllByBankIdOrderByNameAscCodeAsc(id).forEach(b -> map.put(b.getCode().toUpperCase(Locale.ROOT), b));
                return map;
            });
            BankBranch branch = current.get(row.code());
            if (branch == null) {
                branch = new BankBranch();
                branch.setBankId(bankId);
                branch.setCode(row.code());
                created++;
            } else if (row.name().equals(branch.getName()) && Objects.equals(row.swift(), branch.getSwiftCode())
                    && (row.city() == null || row.city().equals(branch.getCity())) && row.status().equals(branch.getStatus())) {
                unchanged++;
                continue;
            } else updated++;
            branch.setName(row.name());
            if (row.city() != null) branch.setCity(row.city());
            branch.setSwiftCode(row.swift());
            branch.setStatus(row.status());
            changed.add(branch);
        }
        branches.saveAll(changed);
        CatalogImportResult result = new CatalogImportResult(banksCreated, banksUpdated, banksUnchanged, created, updated, unchanged);
        audit.record(adminId, "BANK_CATALOG_IMPORTED", "BANK", null, null, Map.of("defaultCountryCode", country, "result", result));
        return result;
    }

    private static String emptyToNull(String value) { return value == null || value.isEmpty() ? null : value; }

    /** TRUE/FALSE, YES/NO, Y/N, 1/0 or ACTIVE/DISABLED; null when not recognised. */
    static String active(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "TRUE", "YES", "Y", "1", "ACTIVE" -> "ACTIVE";
            case "FALSE", "NO", "N", "0", "DISABLED", "INACTIVE" -> "DISABLED";
            default -> null;
        };
    }

    // ---------- helpers ----------

    private void apply(Bank bank, BankInput input, Map<String, String> errors, boolean creating) {
        String name = input == null || input.name() == null ? null : input.name().trim();
        if (name != null || creating) {
            if (name == null || name.length() < 2 || name.length() > 100) errors.put("name", "name must be 2-100 characters");
            else bank.setName(name);
        }
        String status = status(input == null ? null : input.status(), creating ? "DISABLED" : bank.getStatus(), errors);
        bank.setStatus(status);
        if (input != null && input.branchRequired() != null) bank.setBranchRequired(input.branchRequired());
        int min = input != null && input.accountNumberMinLength() != null ? input.accountNumberMinLength()
                : bank.getAccountNumberMinLength() == null ? DEFAULT_MIN_LENGTH : bank.getAccountNumberMinLength();
        int max = input != null && input.accountNumberMaxLength() != null ? input.accountNumberMaxLength()
                : bank.getAccountNumberMaxLength() == null ? DEFAULT_MAX_LENGTH : bank.getAccountNumberMaxLength();
        if (min < LOWEST_LENGTH || max > HIGHEST_LENGTH || min > max) {
            errors.put("accountNumberMinLength", "Lengths must satisfy " + LOWEST_LENGTH + " <= min <= max <= " + HIGHEST_LENGTH);
        } else {
            bank.setAccountNumberMinLength(min);
            bank.setAccountNumberMaxLength(max);
        }
        if (input != null && input.displayOrder() != null) bank.setDisplayOrder(input.displayOrder());
        if (input != null && input.swiftCode() != null) {
            String swift = input.swiftCode().trim().toUpperCase(Locale.ROOT);
            if (!swift.isEmpty() && !SWIFT.matcher(swift).matches())
                errors.put("swiftCode", "SWIFT code must be 8 or 11 letters or digits, e.g. CCEYLKLX");
            else bank.setSwiftCode(swift.isEmpty() ? null : swift);
        }
    }

    private static void apply(BankBranch branch, BranchInput input, Map<String, String> errors, boolean creating) {
        String name = input == null || input.name() == null ? null : input.name().trim();
        if (name != null || creating) {
            if (name == null || name.isEmpty() || name.length() > 150) errors.put("name", "name must be 1-150 characters");
            else branch.setName(name);
        }
        if (input != null && input.city() != null) {
            String city = input.city().trim();
            if (city.length() > 100) errors.put("city", "city must be at most 100 characters");
            else branch.setCity(city.isEmpty() ? null : city);
        }
        if (input != null && input.swiftCode() != null) {
            String swift = input.swiftCode().trim().toUpperCase(Locale.ROOT);
            if (!swift.isEmpty() && !SWIFT.matcher(swift).matches())
                errors.put("swiftCode", "SWIFT code must be 8 or 11 letters or digits, e.g. CCEYLKLX");
            else branch.setSwiftCode(swift.isEmpty() ? null : swift);
        }
        branch.setStatus(status(input == null ? null : input.status(), creating ? "ACTIVE" : branch.getStatus(), errors));
    }

    private static String status(String raw, String fallback, Map<String, String> errors) {
        if (raw == null || raw.isBlank()) return fallback;
        String status = raw.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(status)) {
            errors.put("status", "status must be ACTIVE or DISABLED");
            return fallback;
        }
        return status;
    }

    private void requireBank(Long bankId) {
        if (!banks.existsById(bankId)) throw new ResourceNotFoundException("Bank not found");
    }

    /** One CSV line with "quoted, values" and "" escapes. */
    public static List<String> parseCsvLine(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else if (c == '"') quoted = false;
                else cell.append(c);
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                cells.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    private static BankView view(Bank b, long activeBranches) {
        return new BankView(b.getBankId(), b.getCountryCode(), b.getCode(), b.getName(), b.getStatus(), b.isBranchRequired(),
                b.getAccountNumberMinLength(), b.getAccountNumberMaxLength(), b.getDisplayOrder(), activeBranches,
                b.getSwiftCode());
    }

    private static BranchView view(BankBranch b) {
        return new BranchView(b.getBranchId(), b.getBankId(), b.getCode(), b.getName(), b.getCity(), b.getStatus(),
                b.getSwiftCode());
    }

    private static InvalidFieldsException invalid(String message, Map<String, String> errors) {
        return invalid(message, errors, "BANK_CATALOG_INVALID");
    }

    private static InvalidFieldsException invalid(String message, Map<String, String> errors, String code) {
        return new InvalidFieldsException(message, code, errors);
    }
}
