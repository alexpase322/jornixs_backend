package com.apv.chronotrack.service;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WeeklyTimesheet;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.apv.chronotrack.repository.WorkWeekRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/**
 * The only place that creates work weeks and timesheets. Creation is serialized with a row lock
 * (company for weeks, worker for timesheets) so two first punches cannot create duplicates.
 * Lock order everywhere: worker first, then company.
 */
@Service
@RequiredArgsConstructor
public class WorkWeekService {

    private final WorkWeekRepository workWeekRepository;
    private final WeeklyTimesheetRepository timesheetRepository;
    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;

    /** The Monday to Sunday week a local date belongs to. */
    @Transactional
    public WorkWeek findOrCreateWeek(Company company, LocalDate date) {
        LocalDate start = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate end = start.plusDays(6);
        return workWeekRepository.findFirstByCompanyAndStartDateAndEndDateOrderByIdAsc(company, start, end)
                .orElseGet(() -> {
                    companyRepository.findByIdForUpdate(company.getId());
                    return workWeekRepository.findFirstByCompanyAndStartDateAndEndDateOrderByIdAsc(company, start, end)
                            .orElseGet(() -> createWeek(company, start, end));
                });
    }

    /** Callers must already hold the worker's lock when they also create a week in the same transaction. */
    @Transactional
    public WeeklyTimesheet findOrCreateTimesheet(User worker, WorkWeek week) {
        return timesheetRepository.findFirstByUserAndWorkWeekOrderByIdAsc(worker, week)
                .orElseGet(() -> {
                    userRepository.findByIdForUpdate(worker.getId());
                    return timesheetRepository.findFirstByUserAndWorkWeekOrderByIdAsc(worker, week)
                            .orElseGet(() -> createTimesheet(worker, week));
                });
    }

    private WorkWeek createWeek(Company company, LocalDate start, LocalDate end) {
        WorkWeek week = new WorkWeek();
        week.setCompany(company);
        week.setStartDate(start);
        week.setEndDate(end);
        return workWeekRepository.saveAndFlush(week);
    }

    private WeeklyTimesheet createTimesheet(User worker, WorkWeek week) {
        WeeklyTimesheet timesheet = new WeeklyTimesheet();
        timesheet.setUser(worker);
        timesheet.setWorkWeek(week);
        return timesheetRepository.saveAndFlush(timesheet);
    }
}
