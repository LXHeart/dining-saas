package com.dining.saas.module.merchant.service;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Retained across transaction suspension so a caught nested call still poisons its original owner. */
final class OpeningWriterOwners {
    private static final ThreadLocal<Runnable> ACTIVE = new ThreadLocal<>();
    static void entry() {
        Runnable failure = ACTIVE.get();
        if (failure != null) {
            failure.run();
            throw new IllegalStateException("Opening writer owners cannot be nested");
        }
    }
    static void bind(Runnable failure) {
        entry();
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Missing writer transaction");
        ACTIVE.set(failure);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { if (ACTIVE.get() == failure) ACTIVE.remove(); }
        });
    }
    private OpeningWriterOwners() {}
}
