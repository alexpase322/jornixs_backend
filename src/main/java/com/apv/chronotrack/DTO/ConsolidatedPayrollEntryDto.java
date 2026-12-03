package com.apv.chronotrack.DTO;

import com.apv.chronotrack.models.WorkerType;
import lombok.Data;
import java.math.BigDecimal;

@Data
public class ConsolidatedPayrollEntryDto {
    private Long workerId;
    private String workerName;
    private WorkerType workerType;
    private double totalRegularHours = 0.0;
    private double totalOvertimeHours = 0.0;
    private double totalHours = 0.0;
    private BigDecimal totalPay = BigDecimal.ZERO;
    // Other income (tips, bonus) and deductions (advance, uniform) dated inside the period
    private BigDecimal otherEarnings = BigDecimal.ZERO;
    private BigDecimal deductions = BigDecimal.ZERO;
    // Workplaces the counted work weeks belong to
    private java.util.Set<String> workLocations = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    // Constructor para inicializar con un trabajador
    public ConsolidatedPayrollEntryDto(Long workerId, String workerName) {
        this.workerId = workerId;
        this.workerName = workerName;
    }

    /** Pay for the hours, plus other income, minus deductions. */
    public BigDecimal getNetPay() {
        return totalPay.add(otherEarnings).subtract(deductions);
    }

    public String getWorkLocationName() {
        return String.join(", ", workLocations);
    }
}