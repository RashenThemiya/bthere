package com.jobhub.payments;

import java.util.Set;

/**
 * Funding modes say where booking money came from. Live card money (PayHere or Genie) is real money and may
 * share a wallet; sandbox card money and mock money never mix with it.
 */
public final class FundingModes {
    public static final String PAYHERE = "PAYHERE", PAYHERE_SANDBOX = "PAYHERE_SANDBOX";
    public static final String GENIE = "GENIE", GENIE_SANDBOX = "GENIE_SANDBOX";
    public static final String MOCK = "MOCK";
    public static final Set<String> LIVE_CARD = Set.of(PAYHERE, GENIE);
    public static final Set<String> SANDBOX_CARD = Set.of(PAYHERE_SANDBOX, GENIE_SANDBOX);
    public static final Set<String> CARD = Set.of(PAYHERE, GENIE, PAYHERE_SANDBOX, GENIE_SANDBOX);
    /** Every mode that can settle or refund a card booking. */
    public static final Set<String> CARD_OR_MOCK = Set.of(PAYHERE, GENIE, PAYHERE_SANDBOX, GENIE_SANDBOX, MOCK);
    /** Wallet balances that may pay for a booking (no sandbox money). */
    public static final Set<String> SPENDABLE = Set.of(PAYHERE, GENIE, MOCK);

    private FundingModes() {}

    public static boolean liveCard(String mode) { return mode != null && LIVE_CARD.contains(mode); }
    public static boolean sandboxCard(String mode) { return mode != null && SANDBOX_CARD.contains(mode); }
    public static boolean card(String mode) { return mode != null && CARD.contains(mode); }
    public static boolean in(Set<String> modes, String mode) { return mode != null && modes.contains(mode); }

    /** LIVE, SANDBOX or MOCK; any other value is its own environment. */
    public static String environment(String mode) {
        return liveCard(mode) ? "LIVE" : sandboxCard(mode) ? "SANDBOX" : mode;
    }
    public static boolean sameEnvironment(String a, String b) {
        return a != null && b != null && environment(a).equals(environment(b));
    }
    /** Per-gateway clearing account, so each gateway's settlements reconcile on their own. */
    public static String clearingAccount(String mode) {
        if (MOCK.equals(mode)) return "MOCK_CLEARING";
        if (!card(mode)) throw new IllegalArgumentException("Not a card funding mode: " + mode);
        return mode + "_CLEARING";
    }
    public static String platformFeeAccount(String mode) {
        return sandboxCard(mode) ? "SANDBOX_PLATFORM_FEE" : MOCK.equals(mode) ? "MOCK_PLATFORM_FEE" : "PLATFORM_FEE";
    }
    /** System account that receives a paid withdrawal: money that left the company bank account by transfer. */
    public static String payoutAccount(String mode) {
        if (MOCK.equals(mode)) return "MOCK_PAYOUTS";
        if (!card(mode)) throw new IllegalArgumentException("Not a withdrawable funding mode: " + mode);
        return sandboxCard(mode) ? "SANDBOX_PAYOUTS" : "BANK_PAYOUTS";
    }
}
