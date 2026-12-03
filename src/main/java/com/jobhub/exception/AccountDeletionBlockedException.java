package com.jobhub.exception;

import com.jobhub.dto.account.AccountApi.Blocker;

import java.util.List;

/** 409 ACCOUNT_DELETION_BLOCKED; the body lists every blocker so the app can tell the user what to finish first. */
public class AccountDeletionBlockedException extends ConflictException {
    private final List<Blocker> blockers;

    public AccountDeletionBlockedException(List<Blocker> blockers) {
        super("Your account cannot be deleted yet", "ACCOUNT_DELETION_BLOCKED");
        this.blockers = List.copyOf(blockers);
    }

    public List<Blocker> getBlockers() {
        return blockers;
    }
}
