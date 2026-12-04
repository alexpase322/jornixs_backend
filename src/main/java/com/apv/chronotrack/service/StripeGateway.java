package com.apv.chronotrack.service;

import com.stripe.exception.StripeException;
import com.stripe.model.Event;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Every call the platform panel makes to Stripe, so that tests and the local demo can stand in for it. */
public interface StripeGateway {

    /**
     * A subscription as Stripe has it now. The times are UTC.
     *
     * @param email    of the customer
     * @param itemId   what is charged: a subscription of Jornixs has one price
     * @param liveMode false when it is of Stripe's test mode
     */
    record Subscription(String id, String customerId, String email, String status, String itemId, String priceId, String interval,
                        BigDecimal amount, String currency, LocalDateTime currentPeriodEnd, LocalDateTime trialEnd,
                        boolean cancelAtPeriodEnd, LocalDateTime createdAt, boolean liveMode) {

        public boolean running() {
            return isRunning(status);
        }
    }

    record Invoice(String id, String number, LocalDateTime date, BigDecimal amount, String currency, String status, String hostedUrl) {
    }

    /** Asks Stripe for something small, to know that it answers us. */
    void ping() throws StripeException;

    /** Empty when Stripe has none with that id. */
    Optional<Subscription> subscription(String subscriptionId) throws StripeException;

    /** Every subscription that is running, of every customer. */
    List<Subscription> runningSubscriptions() throws StripeException;

    /** The last ones, newest first. */
    List<Invoice> invoices(String subscriptionId, int howMany) throws StripeException;

    /** From now on, and the difference goes to the next invoice. */
    Subscription changePlan(String subscriptionId, String itemId, String priceId) throws StripeException;

    Subscription setCancelAtPeriodEnd(String subscriptionId, boolean cancel) throws StripeException;

    Subscription setTrialEnd(String subscriptionId, Instant trialEnd) throws StripeException;

    /** Empty when Stripe does not have it any more: it keeps them for 30 days. */
    Optional<Event> event(String eventId) throws StripeException;

    /** The customer is being charged, or will be. */
    static boolean isRunning(String status) {
        return "active".equals(status) || "trialing".equals(status) || "past_due".equals(status);
    }
}
