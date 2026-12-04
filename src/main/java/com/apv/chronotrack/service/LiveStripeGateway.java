package com.apv.chronotrack.service;

import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.Event;
import com.stripe.model.Price;
import com.stripe.model.SubscriptionCollection;
import com.stripe.model.SubscriptionItem;
import com.stripe.net.RequestOptions;
import com.stripe.param.InvoiceListParams;
import com.stripe.param.SubscriptionListParams;
import com.stripe.param.SubscriptionRetrieveParams;
import com.stripe.param.SubscriptionUpdateParams;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** The real Stripe, with the key that PaymentController sets. The local demo has its own gateway. */
@Component
@Profile("!localdev")
public class LiveStripeGateway implements StripeGateway {

    /** Somebody is looking at the screen. */
    private static final RequestOptions READING = limited(8_000);
    /** A change that gives up too early may have been made. */
    private static final RequestOptions CHANGING = limited(30_000);
    private static final int NOT_FOUND = 404;
    private static final long PAGE = 100L;
    private static final String CUSTOMER = "customer";

    private static RequestOptions limited(int millis) {
        return RequestOptions.builder().setConnectTimeout(8_000).setReadTimeout(millis).build();
    }

    @Override
    public void ping() throws StripeException {
        com.stripe.model.Subscription.list(SubscriptionListParams.builder().setLimit(1L).build(), READING);
    }

    @Override
    public Optional<Subscription> subscription(String subscriptionId) throws StripeException {
        try {
            return Optional.of(read(com.stripe.model.Subscription.retrieve(subscriptionId,
                    SubscriptionRetrieveParams.builder().addExpand(CUSTOMER).build(), READING)));
        } catch (InvalidRequestException e) {
            return emptyWhenMissing(e);
        }
    }

    @Override
    public List<Subscription> runningSubscriptions() throws StripeException {
        List<Subscription> running = new ArrayList<>();
        String last = null;
        boolean more = true;
        while (more) {
            // Without a status, Stripe leaves out the canceled ones
            SubscriptionCollection page = com.stripe.model.Subscription.list(SubscriptionListParams.builder()
                    .setLimit(PAGE).setStartingAfter(last).addExpand("data." + CUSTOMER).build(), READING);
            for (com.stripe.model.Subscription subscription : page.getData()) {
                last = subscription.getId();
                if (StripeGateway.isRunning(subscription.getStatus())) {
                    running.add(read(subscription));
                }
            }
            more = Boolean.TRUE.equals(page.getHasMore()) && !page.getData().isEmpty();
        }
        return running;
    }

    @Override
    public List<Invoice> invoices(String subscriptionId, int howMany) throws StripeException {
        return com.stripe.model.Invoice.list(InvoiceListParams.builder().setSubscription(subscriptionId).setLimit((long) howMany).build(), READING)
                .getData().stream().map(LiveStripeGateway::read).toList();
    }

    @Override
    public Subscription changePlan(String subscriptionId, String itemId, String priceId) throws StripeException {
        return update(subscriptionId, SubscriptionUpdateParams.builder()
                .addItem(SubscriptionUpdateParams.Item.builder().setId(itemId).setPrice(priceId).build())
                .setProrationBehavior(SubscriptionUpdateParams.ProrationBehavior.CREATE_PRORATIONS));
    }

    @Override
    public Subscription setCancelAtPeriodEnd(String subscriptionId, boolean cancel) throws StripeException {
        return update(subscriptionId, SubscriptionUpdateParams.builder().setCancelAtPeriodEnd(cancel));
    }

    @Override
    public Subscription setTrialEnd(String subscriptionId, Instant trialEnd) throws StripeException {
        return update(subscriptionId, SubscriptionUpdateParams.builder().setTrialEnd(trialEnd.getEpochSecond())
                .setProrationBehavior(SubscriptionUpdateParams.ProrationBehavior.NONE));
    }

    @Override
    public Optional<Event> event(String eventId) throws StripeException {
        try {
            return Optional.of(Event.retrieve(eventId, READING));
        } catch (InvalidRequestException e) {
            return emptyWhenMissing(e);
        }
    }

    private static Subscription update(String subscriptionId, SubscriptionUpdateParams.Builder change) throws StripeException {
        return read(com.stripe.model.Subscription.retrieve(subscriptionId, READING).update(change.addExpand(CUSTOMER).build(), CHANGING));
    }

    private static <T> Optional<T> emptyWhenMissing(InvalidRequestException e) throws InvalidRequestException {
        if (e.getStatusCode() != null && e.getStatusCode() == NOT_FOUND) {
            return Optional.empty();
        }
        throw e;
    }

    private static Subscription read(com.stripe.model.Subscription subscription) {
        SubscriptionItem item = subscription.getItems() == null || subscription.getItems().getData().isEmpty()
                ? null : subscription.getItems().getData().get(0);
        Price price = item == null ? null : item.getPrice();
        return new Subscription(subscription.getId(), subscription.getCustomer(),
                subscription.getCustomerObject() == null ? null : subscription.getCustomerObject().getEmail(),
                subscription.getStatus(), item == null ? null : item.getId(), price == null ? null : price.getId(),
                price == null || price.getRecurring() == null ? null : price.getRecurring().getInterval(),
                price == null ? null : money(price.getUnitAmount()), currency(subscription.getCurrency()),
                time(subscription.getCurrentPeriodEnd()), time(subscription.getTrialEnd()),
                Boolean.TRUE.equals(subscription.getCancelAtPeriodEnd()), time(subscription.getCreated()),
                !Boolean.FALSE.equals(subscription.getLivemode()));
    }

    private static Invoice read(com.stripe.model.Invoice invoice) {
        return new Invoice(invoice.getId(), invoice.getNumber(), time(invoice.getCreated()), money(invoice.getTotal()),
                currency(invoice.getCurrency()), invoice.getStatus(), invoice.getHostedInvoiceUrl());
    }

    private static BigDecimal money(Long cents) {
        return cents == null ? null : BigDecimal.valueOf(cents, 2);
    }

    private static String currency(String currency) {
        return currency == null ? null : currency.toUpperCase(Locale.ROOT);
    }

    private static LocalDateTime time(Long epochSeconds) {
        return epochSeconds == null ? null : LocalDateTime.ofEpochSecond(epochSeconds, 0, ZoneOffset.UTC);
    }
}
