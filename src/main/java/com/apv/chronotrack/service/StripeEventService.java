package com.apv.chronotrack.service;

import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.StripeEvent;
import com.apv.chronotrack.repository.StripeEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.stripe.model.Event;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Every event Stripe sends is recorded, with what became of it. Recorded first as failed, and changed
 * together with what the event does: so it can always be tried again, and is never done twice.
 */
@Service
@RequiredArgsConstructor
public class StripeEventService {

    private static final Logger log = LoggerFactory.getLogger(StripeEventService.class);
    private static final int TEXT_LENGTH = 255;
    private static final int TYPE_LENGTH = 100;

    private final StripeEventRepository eventRepository;
    private final StripeEventHandler handler;
    private final StripeGateway stripeGateway;
    private final TransactionTemplate transaction;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** From the webhook. Fails only when the event could not be recorded. */
    public void receive(Event event) {
        if (event.getId() == null || event.getType() == null) {
            log.error("No se pudo leer el evento de Stripe");
            return;
        }
        JsonNode object = objectOf(event);
        Optional<Long> known = eventRepository.findIdByEventId(event.getId());
        long id = known.isPresent() ? known.get() : record(event, object);
        process(id, object, known.isPresent(), row -> { });
    }

    /**
     * From the panel: the event is read again from Stripe.
     *
     * @param also in the same transaction, once it is known how it went
     */
    public StripeEvent retry(long id, Consumer<StripeEvent> also) {
        StripeEvent row = eventRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Event not found."));
        if (StripeEvent.PROCESSED.equals(row.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "NO_CHANGE", "This event was already processed.");
        }
        Event event = StripeErrors.call(() -> stripeGateway.event(row.getEventId()))
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "EVENT_GONE",
                        "Stripe does not have this event any more: it keeps them for 30 days."));
        return process(id, objectOf(event), true, also);
    }

    private long record(Event event, JsonNode object) {
        StripeEvent row = new StripeEvent();
        row.setEventId(event.getId());
        row.setType(shorten(event.getType(), TYPE_LENGTH));
        row.setObjectId(shorten(StripeEventHandler.text(object.path("id")), TEXT_LENGTH));
        boolean customer = "customer".equals(object.path("object").asText());
        row.setCustomerId(shorten(StripeEventHandler.id(object.path(customer ? "id" : "customer")), TEXT_LENGTH));
        row.setEmail(shorten(emailIn(object), TEXT_LENGTH));
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).truncatedTo(ChronoUnit.MICROS);
        row.setReceivedAt(now);
        row.setStripeCreatedAt(event.getCreated() == null ? now : time(event.getCreated()));
        row.setStatus(StripeEvent.FAILED);
        row.setError("It was not finished.");
        try {
            return transaction.execute(status -> eventRepository.saveAndFlush(row).getId());
        } catch (DataIntegrityViolationException e) {
            // Stripe sent it twice at the same time
            return eventRepository.findIdByEventId(event.getId()).orElseThrow(() -> e);
        }
    }

    private StripeEvent process(long id, JsonNode object, boolean again, Consumer<StripeEvent> also) {
        try {
            return attempt(id, row -> handler.handle(row, object, again), also);
        } catch (RuntimeException e) {
            log.error("Error procesando evento Stripe [{}]: {}", id, e.getMessage(), e);
            return attempt(id, row -> StripeEventHandler.Outcome.failed(explain(e)), also);
        }
    }

    private interface Work {
        StripeEventHandler.Outcome on(StripeEvent row);
    }

    private StripeEvent attempt(long id, Work work, Consumer<StripeEvent> also) {
        return transaction.execute(status -> {
            boolean open = eventRepository.startAttempt(id) > 0;
            StripeEvent row = eventRepository.findById(id).orElseThrow();
            if (open) {
                StripeEventHandler.Outcome outcome = work.on(row);
                row.setStatus(outcome.status());
                row.setError(outcome.explanation());
                eventRepository.save(row);
                also.accept(row);
            }
            return row;
        });
    }

    /** Only our own words: the others may have anything in them, and are in the log. */
    private static String explain(RuntimeException e) {
        if (e instanceof ApiException || e.getClass() == IllegalStateException.class) {
            return e.getMessage();
        }
        return (e instanceof DataAccessException ? "The database refused it." : "Something unexpected happened.")
                + " The server's log says why.";
    }

    private JsonNode objectOf(Event event) {
        try {
            return objectMapper.readTree(event.getDataObjectDeserializer().getRawJson());
        } catch (JsonProcessingException | RuntimeException e) {
            log.error("No se pudo leer el objeto del evento Stripe: {}", e.getMessage());
            return MissingNode.getInstance();
        }
    }

    private static String emailIn(JsonNode object) {
        for (JsonNode place : new JsonNode[]{object.path("customer_details").path("email"), object.path("customer_email"),
                object.path("receipt_email"), object.path("billing_details").path("email"), object.path("email")}) {
            String email = StripeEventHandler.text(place);
            if (email != null) {
                return email;
            }
        }
        return null;
    }

    static LocalDateTime time(long epochSeconds) {
        return LocalDateTime.ofEpochSecond(epochSeconds, 0, ZoneOffset.UTC);
    }

    private static String shorten(String text, int length) {
        return text != null && text.length() > length ? text.substring(0, length) : text;
    }
}
