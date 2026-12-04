package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.service.PlanCatalog;
import com.apv.chronotrack.service.ShiftLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/** What the panel knows about each company, with the same number of queries for one or for all. */
@Service
@RequiredArgsConstructor
public class PlatformCompanies {

    private static final String CACHE_KEY = "companies";

    private final PlatformCompanyQueries queries;
    private final PlatformCache cache;
    private final Clock clock;

    public record Row(Long id, String name, String plan, String planPriceId, SubscriptionStatus subscriptionStatus,
                      LocalDateTime suspendedAt, LocalDate freeAccessUntil, LocalDateTime createdAt, String timeZone,
                      long workersTotal, long workersActive, long workersInvited, Integer workerLimit, long administrators, long workplaces,
                      LocalDateTime lastPunchAt, long weekPunches, long weekWorkers, LocalDate lastPayDate, long payrollRuns,
                      long openAlerts, long pendingTimesheets, BigDecimal estimatedMonthly) {

        boolean overPlan() {
            return workerLimit != null && workersTotal > workerLimit;
        }
    }

    /** A shift nobody closed. */
    record StaleShift(Long userId, LocalDateTime openedAt, LocalDateTime lastPunchAt) {
    }

    public record StaleShiftRow(String workerName, LocalDateTime since, String workplaceName) {
    }

    /** One company with what is not shown, and what is worked out of it. */
    record Snapshot(PlatformCompanyQueries.Base base, Row row, boolean freeAccess, List<StaleShift> staleShifts) {

        SubscriptionStatus status() {
            return base.status();
        }

        boolean suspended() {
            return base.suspendedAt() != null;
        }

        /** Its people can sign in, as far as the subscription goes. */
        boolean open() {
            return freeAccess || (base.linkedToStripe() && (status() == SubscriptionStatus.ACTIVE || status() == SubscriptionStatus.TRIALING));
        }
    }

    /** Every company, by name. May be some seconds old. */
    @Transactional(readOnly = true)
    public List<Snapshot> all() {
        return cache.get(CACHE_KEY, () -> load(0, Long.MAX_VALUE));
    }

    /** One company, as it is now. */
    @Transactional(readOnly = true)
    public Optional<Snapshot> one(long companyId) {
        return load(companyId, companyId).stream().findFirst();
    }

    /** Whose shifts they are and where, in the same order. */
    @Transactional(readOnly = true)
    public List<StaleShiftRow> describe(Collection<StaleShift> shifts) {
        if (shifts.isEmpty()) {
            return List.of(); // the list of a query cannot be empty
        }
        Map<Long, List<PlatformCompanyQueries.OpenPunch>> openings = queries.punchesAt(
                        shifts.stream().map(StaleShift::userId).collect(Collectors.toSet()),
                        shifts.stream().map(StaleShift::openedAt).collect(Collectors.toSet())).stream()
                .collect(Collectors.groupingBy(PlatformCompanyQueries.OpenPunch::userId));
        return shifts.stream().map(shift -> {
            Optional<PlatformCompanyQueries.OpenPunch> opening = openings.getOrDefault(shift.userId(), List.of()).stream()
                    .filter(punch -> punch.at().equals(shift.openedAt())).findFirst();
            return new StaleShiftRow(opening.map(punch -> nameOf(punch.fullName(), punch.email())).orElse(null), shift.openedAt(),
                    opening.map(PlatformCompanyQueries.OpenPunch::workplaceName).orElse(null));
        }).toList();
    }

    /** Invited workers have no name yet. */
    static String nameOf(String fullName, String email) {
        return fullName != null && !fullName.isBlank() ? fullName : email;
    }

    /** The company for {@link CompanyTime}, which only reads its time zone. Never saved. */
    static Company zoneOf(PlatformCompanyQueries.Base base) {
        Company company = new Company();
        company.setTimeZone(base.timeZone());
        company.setTimeZoneSince(base.timeZoneSince());
        return company;
    }

    LocalDate mondayOf(PlatformCompanyQueries.Base base) {
        return CompanyTime.today(zoneOf(base), clock).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private List<Snapshot> load(long first, long last) {
        LocalDateTime now = PlatformTime.now(clock);
        // It may be a day earlier or later where a company is
        LocalDate earliestMonday = now.toLocalDate().minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate latestMonday = now.toLocalDate().plusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));

        List<PlatformCompanyQueries.Base> companies = queries.companies(first, last);
        Map<Long, PlatformCompanyQueries.People> people = byCompany(queries.people(first, last), PlatformCompanyQueries.People::companyId);
        Map<Long, List<PlatformCompanyQueries.Punches>> punches = queries.punches(first, last, now).stream()
                .collect(Collectors.groupingBy(PlatformCompanyQueries.Punches::companyId));
        Map<Long, List<PlatformCompanyQueries.Week>> weeks = queries.weeks(first, last, earliestMonday, latestMonday, now).stream()
                .collect(Collectors.groupingBy(PlatformCompanyQueries.Week::companyId));
        Map<Long, PlatformCompanyQueries.Payrolls> payrolls = byCompany(queries.payrolls(first, last), PlatformCompanyQueries.Payrolls::companyId);
        Map<Long, Long> alerts = counts(queries.openAlerts(first, last, now));
        Map<Long, Long> timesheets = counts(queries.pendingTimesheets(first, last));
        Map<Long, Long> workplaces = counts(queries.workplaces(first, last));

        List<Snapshot> snapshots = new ArrayList<>();
        for (PlatformCompanyQueries.Base company : companies) {
            Long id = company.id();
            PlatformCompanyQueries.People who = people.getOrDefault(id, new PlatformCompanyQueries.People(id, 0L, 0L, 0L, 0L));
            List<PlatformCompanyQueries.Punches> recorded = punches.getOrDefault(id, List.of());
            List<StaleShift> stale = staleShifts(recorded, now);
            LocalDate monday = mondayOf(company);
            PlatformCompanyQueries.Week week = weeks.getOrDefault(id, List.of()).stream()
                    .filter(found -> found.monday().equals(monday)).findFirst()
                    .orElse(new PlatformCompanyQueries.Week(id, monday, 0L, 0L));
            PlatformCompanyQueries.Payrolls paid = payrolls.getOrDefault(id, new PlatformCompanyQueries.Payrolls(id, null, 0L));
            boolean freeAccess = company.freeAccessUntil() != null
                    && !company.freeAccessUntil().isBefore(CompanyTime.today(zoneOf(company), clock));
            Row row = new Row(id, company.name(), company.plan(), company.planPriceId(), company.status(), company.suspendedAt(),
                    company.freeAccessUntil(), PlatformTime.fromServer(company.createdAt()), company.timeZone(),
                    who.workers(), who.activeWorkers(), who.invitedWorkers(), workerLimit(company.plan()), who.administrators(),
                    workplaces.getOrDefault(id, 0L), lastReal(recorded), week.punches(), week.workers(),
                    paid.lastPayDate(), paid.runs(), alerts.getOrDefault(id, 0L) + stale.size(), timesheets.getOrDefault(id, 0L), estimatedMonthly(company));
            snapshots.add(new Snapshot(company, row, freeAccess, stale));
        }
        return snapshots;
    }

    /** What the company brings in per month, when that is known. */
    private static BigDecimal estimatedMonthly(PlatformCompanyQueries.Base company) {
        return !company.paying() ? null : PlanCatalog.find(company.planPriceId()).map(PlanCatalog.Plan::monthlyAmount).orElse(null);
    }

    /** Null when the plan has no limit. */
    private static Integer workerLimit(String plan) {
        int limit = PlanCatalog.workerLimit(plan);
        return limit == Integer.MAX_VALUE ? null : limit;
    }

    private static LocalDateTime lastReal(Collection<PlatformCompanyQueries.Punches> recorded) {
        return recorded.stream().map(PlatformCompanyQueries.Punches::lastReal).filter(at -> at != null)
                .max(Comparator.naturalOrder()).orElse(null);
    }

    /** Like {@link ShiftLookup#staleShifts}, for everyone at once: active workers who forgot to clock out. */
    private static List<StaleShift> staleShifts(Collection<PlatformCompanyQueries.Punches> recorded, LocalDateTime now) {
        return recorded.stream()
                .filter(worker -> worker.active() && worker.role() == RoleName.ROLE_TRABAJADOR)
                .filter(worker -> worker.lastOut() == null || worker.last().isAfter(worker.lastOut()))
                .map(worker -> new StaleShift(worker.userId(), openedAt(worker), worker.last()))
                .filter(shift -> Duration.between(shift.openedAt(), now).compareTo(ShiftLookup.STALE_AFTER) > 0)
                .sorted(Comparator.comparing(StaleShift::openedAt).thenComparing(StaleShift::userId))
                .toList();
    }

    /** The clock-in of the open shift, or its last punch when there is none. */
    private static LocalDateTime openedAt(PlatformCompanyQueries.Punches worker) {
        boolean clockedIn = worker.lastIn() != null && (worker.lastOut() == null || !worker.lastIn().isBefore(worker.lastOut()));
        return clockedIn ? worker.lastIn() : worker.last();
    }

    private static <T> Map<Long, T> byCompany(List<T> rows, Function<T, Long> companyId) {
        Map<Long, T> byId = new HashMap<>();
        rows.forEach(row -> byId.put(companyId.apply(row), row));
        return byId;
    }

    private static Map<Long, Long> counts(List<PlatformCompanyQueries.Count> rows) {
        return rows.stream().collect(Collectors.toMap(PlatformCompanyQueries.Count::companyId, PlatformCompanyQueries.Count::count));
    }
}
