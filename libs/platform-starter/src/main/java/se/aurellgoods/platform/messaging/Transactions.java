package se.aurellgoods.platform.messaging;

import org.springframework.transaction.support.TransactionSynchronizationManager;

final class Transactions {

    private Transactions() {
    }

    /** Outbox writes and processed-event marks only make sense inside the caller's transaction. */
    static void requireActive(String operation) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(operation + " must run inside a transaction (e.g. a @Transactional method)");
        }
    }
}
