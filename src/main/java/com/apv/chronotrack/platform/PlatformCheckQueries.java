package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.Company;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.time.LocalDate;
import java.util.List;

/** What should not be in the database. They only read. */
public interface PlatformCheckQueries extends Repository<Company, Long> {

    String ROW = "SELECT new com.apv.chronotrack.platform.PlatformCheckQueries$";

    record DuplicateWeek(Long companyId, String companyName, LocalDate start, LocalDate end, Long copies) {
    }

    record DuplicateTimesheet(Long companyId, String companyName, String fullName, String email, LocalDate start, Long copies) {
    }

    record Place(Long companyId, String companyName, String name) {
    }

    record Person(Long companyId, String companyName, String fullName, String email) {
    }

    record DuplicatePayment(String invoiceId, String status, String customerEmail, String stripeCustomerId, Long copies) {
    }

    record WithoutZone(Long companyId, String companyName, Long punches) {
    }

    @Query(ROW + "DuplicateWeek(c.id, c.companyName, w.startDate, w.endDate, COUNT(w.id)) FROM WorkWeek w JOIN w.company c "
            + "GROUP BY c.id, c.companyName, w.startDate, w.endDate HAVING COUNT(w.id) > 1 ORDER BY c.id, w.startDate")
    List<DuplicateWeek> duplicateWeeks();

    @Query(ROW + "DuplicateTimesheet(c.id, c.companyName, u.fullName, u.email, w.startDate, COUNT(s.id)) "
            + "FROM WeeklyTimesheet s JOIN s.user u JOIN u.company c JOIN s.workWeek w "
            + "GROUP BY c.id, c.companyName, u.id, u.fullName, u.email, w.id, w.startDate HAVING COUNT(s.id) > 1 ORDER BY c.id, u.id, w.startDate")
    List<DuplicateTimesheet> duplicateTimesheets();

    @Query(ROW + "WithoutZone(c.id, c.companyName, COUNT(t.id)) FROM TimeLog t JOIN t.user u JOIN u.company c "
            + "WHERE c.timeZone IS NULL OR TRIM(c.timeZone) = '' GROUP BY c.id, c.companyName ORDER BY c.id")
    List<WithoutZone> punchesWithoutZone();

    @Query(ROW + "Place(c.id, c.companyName, l.name) FROM WorkLocation l JOIN l.company c "
            + "WHERE l.latitude IS NULL OR l.longitude IS NULL OR (l.latitude = 0 AND l.longitude = 0) ORDER BY c.id, l.id")
    List<Place> workplacesWithoutCoordinates();

    /** The same invoice with the same result; failed and then paid is not a copy. */
    @Query(ROW + "DuplicatePayment(p.stripeSessionId, p.status, MAX(p.customerEmail), MAX(p.stripeCustomerId), COUNT(p.id)) FROM Payment p "
            + "WHERE p.stripeSessionId IS NOT NULL GROUP BY p.stripeSessionId, p.status HAVING COUNT(p.id) > 1 ORDER BY p.stripeSessionId, p.status")
    List<DuplicatePayment> duplicatePayments();

    @Query(ROW + "Person(c.id, c.companyName, u.fullName, u.email) FROM User u JOIN u.company c "
            + "WHERE u.hourlyRate IS NULL ORDER BY c.id, u.id")
    List<Person> withoutHourlyRate();
}
