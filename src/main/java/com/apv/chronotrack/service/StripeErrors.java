package com.apv.chronotrack.service;

import com.apv.chronotrack.exception.ApiException;
import com.stripe.exception.CardException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

/** What is told when Stripe refuses something or does not answer. */
public final class StripeErrors {

    private static final Logger log = LoggerFactory.getLogger(StripeErrors.class);
    private static final int BAD_KEY = 401;
    private static final int KEY_NOT_ALLOWED = 403;

    private StripeErrors() {
    }

    public interface Call<T> {
        T run() throws StripeException;
    }

    /** Stripe's failures as one kind of error. */
    public static <T> T call(Call<T> call) {
        try {
            return call.run();
        } catch (StripeException e) {
            log.warn("Stripe: {}", e.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "STRIPE_ERROR", explain(e));
        }
    }

    /** Stripe's own words only when they are about the request: the others may have part of the key. */
    private static String explain(StripeException e) {
        Integer status = e.getStatusCode();
        if (status != null && (status == BAD_KEY || status == KEY_NOT_ALLOWED)) {
            return "Stripe does not accept our key.";
        }
        if (e instanceof InvalidRequestException || e instanceof CardException) {
            return "Stripe refused it: " + e.getUserMessage();
        }
        return "Stripe did not answer. Please try again in a moment.";
    }
}
