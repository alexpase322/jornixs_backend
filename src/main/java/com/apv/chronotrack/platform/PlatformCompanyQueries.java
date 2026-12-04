package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.SubscriptionStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Figures of the companies. Each query answers for every company at once (joined by id in Java), or
 * for one: the same id as first and last. Nothing sensitive is read.
 */
public interface PlatformCompanyQueries extends Repository<Company, Long> {

    String ROW = "SELECT new com.apv.chronotrack.platform.PlatformCompanyQueries$";
    String WORKER = "com.apv.chronotrack.models.RoleName.ROLE_TRABAJADOR";
    String ADMIN = "com.apv.chronotrack.models.RoleName.ROLE_ADMINISTRADOR";
    /** Recorded by the worker, not by the system or an administrator. Old rows have no source. */
    String REAL_PUNCH = "(t.source IS NULL OR t.source IN ('BUTTON', 'SCAN'))";

    record Base(Long id, String name, String plan, String planPriceId, SubscriptionStatus status, String stripeCustomerId,
                String stripeSubscriptionId, String timeZone, LocalDateTime timeZoneSince, LocalDateTime createdAt,
                LocalDateTime suspendedAt, LocalDate freeAccessUntil) {

        boolean linkedToStripe() {
            return stripeCustomerId != null && stripeSubscriptionId != null;
        }

        /** Counts as paying. Companies that never had a subscription are active too, for nothing. */
        boolean paying() {
            return linkedToStripe() && (status == SubscriptionStatus.ACTIVE || status == SubscriptionStatus.PAST_DUE);
        }
    }

    record People(Long companyId, Long workers, Long activeWorkers, Long invitedWorkers, Long administrators) {
    }

    /** One person's punches up to now: the last real one, and what tells whether a shift is open. */
    record Punches(Long companyId, Long userId, Boolean active, RoleName role, LocalDateTime lastReal, LocalDateTime last,
                   LocalDateTime lastIn, LocalDateTime lastOut) {
    }

    record Week(Long companyId, LocalDate monday, Long punches, Long workers) {
    }

    record Payrolls(Long companyId, LocalDate lastPayDate, Long runs) {
    }

    record Count(Long companyId, Long count) {
    }

    record Details(String address, String phoneNumber, String einLast4, String suspendedReason, String logoUrl) {
    }

    record Administrator(Long id, String fullName, String email, boolean active, LocalDateTime createdAt, LocalDateTime lastLoginAt) {
    }

    record Workplace(Long id, String name, String address, Long workers) {
    }

    record Run(Long id, LocalDate periodStart, LocalDate periodEnd, LocalDate payDate, Long employees, BigDecimal grossPay, BigDecimal netPay) {
    }

    record Punch(Long id, Long userId, EventType type, LocalDateTime at, String source) {
    }

    record OpenPunch(Long userId, String fullName, String email, LocalDateTime at, String workplaceName) {
    }

    record AdminEmail(Long companyId, String email) {
    }

    @Query(ROW + "Base(c.id, c.companyName, c.subscriptionPlan, c.planPriceId, c.subscriptionStatus, c.stripeCustomerId, "
            + "c.stripeSubscriptionId, c.timeZone, c.timeZoneSince, c.createdAt, c.suspendedAt, c.freeAccessUntil) "
            + "FROM Company c WHERE c.id BETWEEN :first AND :last ORDER BY LOWER(c.companyName), c.id")
    List<Base> companies(@Param("first") long first, @Param("last") long last);

    @Query(ROW + "People(u.company.id, "
            + "SUM(CASE WHEN r.roleName = " + WORKER + " THEN 1L ELSE 0L END), "
            + "SUM(CASE WHEN r.roleName = " + WORKER + " AND u.accountActive = true THEN 1L ELSE 0L END), "
            + "SUM(CASE WHEN r.roleName = " + WORKER + " AND u.accountActive = false AND u.registrationToken IS NOT NULL THEN 1L ELSE 0L END), "
            + "SUM(CASE WHEN r.roleName = " + ADMIN + " AND u.accountActive = true THEN 1L ELSE 0L END)) "
            + "FROM User u JOIN u.role r WHERE u.company.id BETWEEN :first AND :last GROUP BY u.company.id")
    List<People> people(@Param("first") long first, @Param("last") long last);

    @Query(ROW + "Punches(u.company.id, u.id, u.accountActive, r.roleName, "
            + "MAX(CASE WHEN " + REAL_PUNCH + " THEN t.timestamp END), MAX(t.timestamp), "
            + "MAX(CASE WHEN t.eventType = com.apv.chronotrack.models.EventType.INGRESO THEN t.timestamp END), "
            + "MAX(CASE WHEN t.eventType = com.apv.chronotrack.models.EventType.SALIDA THEN t.timestamp END)) "
            + "FROM TimeLog t JOIN t.user u JOIN u.role r WHERE t.timestamp <= :now AND u.company.id BETWEEN :first AND :last "
            + "GROUP BY u.company.id, u.id, u.accountActive, r.roleName")
    List<Punches> punches(@Param("first") long first, @Param("last") long last, @Param("now") LocalDateTime now);

    /** By the week the punches are in. Which one is the current week depends on each company's time zone. */
    @Query(ROW + "Week(w.company.id, w.startDate, COUNT(t.id), COUNT(DISTINCT t.user.id)) FROM TimeLog t JOIN t.workWeek w "
            + "WHERE w.startDate BETWEEN :earliest AND :latest AND t.timestamp <= :now AND " + REAL_PUNCH
            + " AND w.company.id BETWEEN :first AND :last GROUP BY w.company.id, w.startDate")
    List<Week> weeks(@Param("first") long first, @Param("last") long last, @Param("earliest") LocalDate earliest,
                     @Param("latest") LocalDate latest, @Param("now") LocalDateTime now);

    @Query(ROW + "Payrolls(r.company.id, MAX(r.payDate), COUNT(r.id)) FROM PayrollRun r "
            + "WHERE r.company.id BETWEEN :first AND :last GROUP BY r.company.id")
    List<Payrolls> payrolls(@Param("first") long first, @Param("last") long last);

    @Query(ROW + "Count(a.company.id, COUNT(a.id)) FROM TimeAlert a WHERE a.resolvedAt IS NULL AND a.createdAt <= :now "
            + "AND a.company.id BETWEEN :first AND :last GROUP BY a.company.id")
    List<Count> openAlerts(@Param("first") long first, @Param("last") long last, @Param("now") LocalDateTime now);

    @Query(ROW + "Count(w.company.id, COUNT(s.id)) FROM WeeklyTimesheet s JOIN s.workWeek w "
            + "WHERE s.status = com.apv.chronotrack.models.TimesheetStatus.SUBMITTED "
            + "AND w.company.id BETWEEN :first AND :last GROUP BY w.company.id")
    List<Count> pendingTimesheets(@Param("first") long first, @Param("last") long last);

    @Query(ROW + "Count(l.company.id, COUNT(l.id)) FROM WorkLocation l WHERE l.company.id BETWEEN :first AND :last GROUP BY l.company.id")
    List<Count> workplaces(@Param("first") long first, @Param("last") long last);

    // --- One company ---

    /** Only the end of the EIN leaves the database. */
    @Query(ROW + "Details(c.address, c.phoneNumber, RIGHT(c.ein, 4), c.suspendedReason, c.logoUrl) FROM Company c WHERE c.id = :id")
    Optional<Details> details(@Param("id") long id);

    @Query(ROW + "Administrator(u.id, u.fullName, u.email, u.accountActive, u.createdAt, u.lastLoginAt) "
            + "FROM User u WHERE u.company.id = :id AND u.role.roleName = " + ADMIN + " ORDER BY u.id")
    List<Administrator> administrators(@Param("id") long id);

    @Query(ROW + "Workplace(l.id, l.name, l.address, (SELECT COUNT(a.id) FROM UserWorkLocationAssignment a "
            + "WHERE a.workLocation = l AND a.isCurrent = true AND a.user.accountActive = true)) "
            + "FROM WorkLocation l WHERE l.company.id = :id ORDER BY LOWER(l.name), l.id")
    List<Workplace> workplacesOf(@Param("id") long id);

    @Query(ROW + "Run(r.id, r.periodStart, r.periodEnd, r.payDate, COUNT(s.id), SUM(s.grossPay), SUM(s.netPay)) "
            + "FROM PayrollRun r LEFT JOIN r.stubs s WHERE r.company.id = :id "
            + "GROUP BY r.id, r.periodStart, r.periodEnd, r.payDate ORDER BY r.payDate DESC, r.id DESC")
    List<Run> payrollRuns(@Param("id") long id, Pageable page);

    @Query(ROW + "Punch(t.id, t.user.id, t.eventType, t.timestamp, t.source) FROM TimeLog t "
            + "WHERE t.workWeek.company.id = :id AND t.workWeek.startDate = :monday ORDER BY t.user.id, t.timestamp, t.id")
    List<Punch> punchesOfWeek(@Param("id") long id, @Param("monday") LocalDate monday);

    /** The punches at these moments. May bring one of somebody else at the same moment: match the user. */
    @Query(ROW + "OpenPunch(u.id, u.fullName, u.email, t.timestamp, t.workLocationName) FROM TimeLog t JOIN t.user u "
            + "WHERE u.id IN :users AND t.timestamp IN :moments ORDER BY u.id, t.timestamp, t.id")
    List<OpenPunch> punchesAt(@Param("users") Collection<Long> users, @Param("moments") Collection<LocalDateTime> moments);

    @Query(ROW + "AdminEmail(u.company.id, LOWER(u.email)) FROM User u WHERE u.role.roleName = " + ADMIN)
    List<AdminEmail> adminEmails();

    // --- Platform ---

    @Query("SELECT MAX(t.timestamp) FROM TimeLog t WHERE t.timestamp <= :now AND " + REAL_PUNCH)
    Optional<LocalDateTime> lastPunch(@Param("now") LocalDateTime now);

    /** The same EIN with or without its hyphen. */
    @Query("SELECT COUNT(c.id) FROM Company c WHERE REPLACE(c.ein, '-', '') = :digits AND c.id <> :id")
    long countOtherWithEin(@Param("digits") String digits, @Param("id") long id);
}
