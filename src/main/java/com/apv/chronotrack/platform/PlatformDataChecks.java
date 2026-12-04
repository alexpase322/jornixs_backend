package com.apv.chronotrack.platform;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** What should not be in the data, and where it is. Nothing is fixed here. */
@Service
@RequiredArgsConstructor
public class PlatformDataChecks {

    private static final int ROWS = 50;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final PlatformCompanies companies;
    private final PlatformCompanyQueries companyQueries;
    private final PlatformCheckQueries queries;

    public record Row(Long companyId, String companyName, String detail) {
    }

    /** @param rows the first ones */
    public record Check(String code, String severity, String title, String explanation, long count, List<Row> rows) {

        private static Check of(String code, String severity, String title, String explanation, List<Row> rows) {
            return new Check(code, severity, title, explanation, rows.size(), rows.stream().limit(ROWS).toList());
        }
    }

    /** Every check, also the ones that found nothing. */
    @Transactional(readOnly = true)
    public List<Check> run() {
        List<PlatformCompanies.Snapshot> all = companies.all();
        return List.of(
                Check.of("DUPLICATE_WEEKS", "danger", "Work weeks created twice",
                        "The same week of a company exists more than once, so its hours may be split between the copies.",
                        queries.duplicateWeeks().stream().map(week -> new Row(week.companyId(), week.companyName(),
                                week.start() + " to " + week.end() + ", " + week.copies() + " times")).toList()),
                Check.of("DUPLICATE_TIMESHEETS", "danger", "Timesheets created twice",
                        "A worker has more than one timesheet for the same week. Approving one does not approve the other.",
                        queries.duplicateTimesheets().stream().map(sheet -> new Row(sheet.companyId(), sheet.companyName(),
                                PlatformCompanies.nameOf(sheet.fullName(), sheet.email()) + ", week of " + sheet.start() + ", "
                                        + sheet.copies() + " times")).toList()),
                Check.of("OPEN_SHIFTS", "warning", "Shifts open for more than 16 hours",
                        "Somebody forgot to clock out. The company's administrator sees it in the time alerts.",
                        openShifts(all)),
                Check.of("NO_TIME_ZONE", "warning", "Companies with punches and no time zone",
                        "Their days and weeks are counted in UTC, which moves punches at night to another day.",
                        queries.punchesWithoutZone().stream().map(company -> new Row(company.companyId(), company.companyName(),
                                company.punches() + (company.punches() == 1 ? " punch" : " punches"))).toList()),
                Check.of("NO_COORDINATES", "warning", "Workplaces without coordinates",
                        "The distance to the workplace cannot be checked when somebody punches.",
                        queries.workplacesWithoutCoordinates().stream().map(place ->
                                new Row(place.companyId(), place.companyName(), place.name())).toList()),
                Check.of("DUPLICATE_PAYMENTS", "warning", "Payments stored twice",
                        "Stripe told the same payment more than once. The figures of the overview count it once.",
                        duplicatePayments(all)),
                Check.of("NO_HOURLY_RATE", "danger", "People with no hourly rate",
                        "Screens that calculate pay fail while somebody has no rate. Zero is a rate.",
                        queries.withoutHourlyRate().stream().map(person -> new Row(person.companyId(), person.companyName(),
                                PlatformCompanies.nameOf(person.fullName(), person.email()))).toList()),
                Check.of("OVER_PLAN", "warning", "Companies over their plan",
                        "They have more workers than their plan allows, and cannot invite more until they change it.",
                        all.stream().map(PlatformCompanies.Snapshot::row).filter(PlatformCompanies.Row::overPlan).map(row ->
                                new Row(row.id(), row.name(), row.workersTotal() + " workers of " + row.workerLimit()
                                        + (row.plan() == null ? ", no plan" : ", plan " + row.plan()))).toList()),
                Check.of("NO_STRIPE", "warning", "Companies with no Stripe subscription and no free access",
                        "Nobody in them can sign in. Link their subscription, or give them free access.",
                        all.stream().filter(company -> !company.base().linkedToStripe() && !company.freeAccess()).map(company ->
                                new Row(company.row().id(), company.row().name(), missing(company.base()))).toList()));
    }

    private static String missing(PlatformCompanyQueries.Base company) {
        return company.stripeCustomerId() == null && company.stripeSubscriptionId() == null ? "No Stripe customer nor subscription"
                : company.stripeCustomerId() == null ? "No Stripe customer" : "No Stripe subscription";
    }

    private List<Row> openShifts(List<PlatformCompanies.Snapshot> all) {
        List<PlatformCompanies.StaleShift> shifts = new ArrayList<>();
        List<PlatformCompanies.Row> owners = new ArrayList<>();
        all.forEach(company -> company.staleShifts().forEach(shift -> {
            shifts.add(shift);
            owners.add(company.row());
        }));
        List<PlatformCompanies.StaleShiftRow> described = companies.describe(shifts);
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < described.size(); i++) {
            PlatformCompanies.StaleShiftRow shift = described.get(i);
            rows.add(new Row(owners.get(i).id(), owners.get(i).name(), (shift.workerName() == null ? "" : shift.workerName() + ", ")
                    + "since " + TIME.format(shift.since()) + " UTC" + (shift.workplaceName() == null ? "" : ", " + shift.workplaceName())));
        }
        return rows;
    }

    private List<Row> duplicatePayments(List<PlatformCompanies.Snapshot> all) {
        PlatformPayers payers = new PlatformPayers(all.stream().map(PlatformCompanies.Snapshot::base).toList(), companyQueries.adminEmails());
        return queries.duplicatePayments().stream().map(payment -> {
            Optional<PlatformPayers.Payer> payer = payers.find(payment.stripeCustomerId(), payment.customerEmail());
            return new Row(payer.map(PlatformPayers.Payer::companyId).orElse(null), payer.map(PlatformPayers.Payer::companyName).orElse(null),
                    payment.invoiceId() + " (" + payment.status() + "), " + payment.copies() + " times");
        }).toList();
    }
}
