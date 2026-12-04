package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Payment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** Payments as they were stored. Which company paid is worked out in {@link PlatformPayers}. */
public interface PlatformPaymentQueries extends Repository<Payment, Long> {

    String ROW = "SELECT new com.apv.chronotrack.platform.PlatformPaymentQueries$";
    String PAYMENT = ROW + "Row(p.id, p.paidAt, p.date, p.amount, p.currency, p.status, p.customerEmail, p.stripeSessionId, p.stripeCustomerId) FROM Payment p ";
    String AT = "COALESCE(p.paidAt, p.date)";
    /** Stripe may have told the same thing more than once. */
    String ONCE = "NOT EXISTS (SELECT d.id FROM Payment d WHERE d.stripeSessionId = p.stripeSessionId AND d.status = p.status AND d.id < p.id)";

    /** @param paidAt UTC; null on old rows, which only have the time they were stored, in the server's zone */
    record Row(Long id, LocalDateTime paidAt, LocalDateTime date, Double amount, String currency, String status, String customerEmail,
               String invoiceId, String stripeCustomerId) {

        LocalDateTime at() {
            return paidAt != null ? paidAt : PlatformTime.fromServer(date);
        }
    }

    record Month(Integer year, Integer month, String status, String currency, Long count, Double amount) {
    }

    record Total(String currency, String status, Double amount) {
    }

    record TrialStart(String stripeCustomerId, LocalDateTime date) {
    }

    /** By the Stripe customer; by an administrator's e-mail when the customer is no company's. */
    @Query(PAYMENT + "WHERE p.stripeCustomerId = :customer OR (LOWER(p.customerEmail) IN :emails "
            + "AND NOT EXISTS (SELECT c.id FROM Company c WHERE c.stripeCustomerId = p.stripeCustomerId)) "
            + "ORDER BY " + AT + " DESC, p.id DESC")
    List<Row> ofCompany(@Param("customer") String customer, @Param("emails") Collection<String> emails, Pageable page);

    /** The payments of {@link #ofCompany}, or of everyone when there is no company. */
    String FILTER = "WHERE " + AT + " >= :from AND " + AT + " < :to AND (:status = 'ALL' OR p.status = :status) "
            + "AND (:companyId = -1L OR p.stripeCustomerId = :customer OR (LOWER(p.customerEmail) IN :emails "
            + "AND NOT EXISTS (SELECT c.id FROM Company c WHERE c.stripeCustomerId = p.stripeCustomerId)))";

    @Query(value = PAYMENT + FILTER + " ORDER BY " + AT + " DESC, p.id DESC", countQuery = "SELECT COUNT(p.id) FROM Payment p " + FILTER)
    Page<Row> search(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to, @Param("status") String status,
                     @Param("companyId") long companyId, @Param("customer") String customer, @Param("emails") Collection<String> emails,
                     Pageable page);

    @Query(ROW + "Total(p.currency, p.status, SUM(p.amount)) FROM Payment p " + FILTER
            + " AND p.status IN ('succeeded', 'failed') AND " + ONCE + " GROUP BY p.currency, p.status")
    List<Total> totals(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to, @Param("status") String status,
                       @Param("companyId") long companyId, @Param("customer") String customer, @Param("emails") Collection<String> emails);

    @Query(PAYMENT + "ORDER BY " + AT + " DESC, p.id DESC")
    List<Row> latest(Pageable page);

    @Query(ROW + "Month(YEAR(" + AT + "), MONTH(" + AT + "), p.status, p.currency, COUNT(p.id), SUM(p.amount)) FROM Payment p "
            + "WHERE p.status IN ('succeeded', 'failed') AND " + AT + " >= :from AND " + ONCE
            + " GROUP BY YEAR(" + AT + "), MONTH(" + AT + "), p.status, p.currency")
    List<Month> months(@Param("from") LocalDateTime from);

    /** Failed and not paid since. */
    @Query(PAYMENT + "WHERE p.status = 'failed' AND " + AT + " >= :from AND " + ONCE
            + " AND NOT EXISTS (SELECT s.id FROM Payment s WHERE s.stripeSessionId = p.stripeSessionId AND s.status = 'succeeded') "
            + "ORDER BY " + AT + " DESC, p.id DESC")
    List<Row> failedNotPaid(@Param("from") LocalDateTime from);

    @Query(ROW + "TrialStart(p.stripeCustomerId, MAX(" + AT + ")) FROM Payment p "
            + "WHERE p.status = 'trial_started' AND p.stripeCustomerId IS NOT NULL AND " + AT + " >= :from GROUP BY p.stripeCustomerId")
    List<TrialStart> trialStarts(@Param("from") LocalDateTime from);
}
