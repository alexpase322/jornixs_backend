package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.WeeklyPaySummaryDto;
import com.apv.chronotrack.DTO.WorkWeekDto;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.LunchPolicy;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.payroll.CompanyTime;
import com.apv.chronotrack.payroll.WorkedTime;
import com.apv.chronotrack.repository.LunchPolicyRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository; // Necesitarás este
import com.apv.chronotrack.models.WeeklyTimesheet; // Y este
import com.apv.chronotrack.models.TimesheetStatus; // Y este
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PayrollCalculationService {

    // Asegúrate de tener este repositorio inyectado
    private final WeeklyTimesheetRepository timesheetRepository;
    private final LunchPolicyRepository lunchPolicyRepository;
    private static final double WEEKLY_HOURS_THRESHOLD = 40.0;
    private static final BigDecimal OVERTIME_RATE_MULTIPLIER = new BigDecimal("1.5");

    /**
     * MÉTODO 1: CALCULAR PAGO SEMANAL
     * Este método calcula el pago de una semana, incluyendo horas extras.
     * Ahora recibe los logs como parámetro para ser más eficiente.
     */
    public WeeklyPaySummaryDto calculateWeeklyPay(User user, WorkWeek week, List<TimeLog> logs) {
        return calculateWeeklyPay(user, week, logs, lunchRulesFor(user.getCompany()));
    }

    /**
     * Same as above with the company's lunch rules already loaded. Callers that go through many
     * workers and weeks load the rules once with {@link #lunchRulesFor(Company)} and pass them in.
     */
    public WeeklyPaySummaryDto calculateWeeklyPay(User user, WorkWeek week, List<TimeLog> logs, List<WorkedTime.Rule> lunchRules) {

        // 1. Llama al método robusto para calcular el total de horas
        double totalHours = WorkedTime.paidHours(logs, lunchRules, CompanyTime.dayOf(user.getCompany()));

        double regularHours = 0;
        double overtimeHours = 0;

        if (totalHours > WEEKLY_HOURS_THRESHOLD) {
            regularHours = WEEKLY_HOURS_THRESHOLD;
            overtimeHours = totalHours - WEEKLY_HOURS_THRESHOLD;
        } else {
            regularHours = totalHours;
        }

        BigDecimal hourlyRate = user.getHourlyRate();
        BigDecimal overtimeRate = hourlyRate.multiply(OVERTIME_RATE_MULTIPLIER);

        BigDecimal regularPay = hourlyRate.multiply(BigDecimal.valueOf(regularHours));
        BigDecimal overtimePay = overtimeRate.multiply(BigDecimal.valueOf(overtimeHours));
        BigDecimal totalPay = regularPay.add(overtimePay).setScale(2, RoundingMode.HALF_UP);

        // 2. Buscamos el estado de la hoja de horas
        WeeklyTimesheet timesheet = timesheetRepository.findByUserAndWorkWeek(user, week).orElse(null);
        TimesheetStatus status = (timesheet != null) ? timesheet.getStatus() : TimesheetStatus.OPEN;

        // 3. Construimos el DTO de la semana
        WorkWeekDto weekDto = WorkWeekDto.builder()
                .id(week.getId())
                .startDate(week.getStartDate())
                .endDate(week.getEndDate())
                .build();

        return WeeklyPaySummaryDto.builder()
                .workWeek(weekDto)
                .workerId(user.getId())
                .workerName(user.getFullName())
                .totalHours(totalHours)
                .regularHours(regularHours)
                .overtimeHours(overtimeHours)
                .regularPay(regularPay)
                .overtimePay(overtimePay)
                .totalPay(totalPay)
                .status(status) // <-- Asegúrate de que el DTO incluya el estado
                .build();
    }

    /**
     * MÉTODO 2: CALCULAR HORAS
     * Este es el método robusto y centralizado para calcular el total de horas.
     */
    public double calculateHoursForLogs(List<TimeLog> logs) {
        // Without a company lunch rule: only the lunch the worker punched is left out.
        return calculateHoursForLogs(logs, List.of());
    }

    /**
     * Paid hours for a set of clock events, applying the company's lunch rules: on each work day
     * that qualifies, at least the rule's minutes are taken off, or the lunch actually punched
     * when that was longer. See {@link WorkedTime}.
     */
    public double calculateHoursForLogs(List<TimeLog> logs, List<WorkedTime.Rule> lunchRules) {
        return WorkedTime.paidHours(logs, lunchRules);
    }

    /** The lunch rules of a company, oldest first. Empty when the company never set one. */
    public List<WorkedTime.Rule> lunchRulesFor(Company company) {
        if (company == null) {
            return List.of();
        }
        return lunchPolicyRepository.findByCompanyOrderByEffectiveFromAscIdAsc(company).stream()
                .map(PayrollCalculationService::toRule)
                .toList();
    }

    public static WorkedTime.Rule toRule(LunchPolicy policy) {
        return new WorkedTime.Rule(policy.getEffectiveFrom(), policy.getLunchMinutes(), policy.getMinShiftMinutes());
    }
}
