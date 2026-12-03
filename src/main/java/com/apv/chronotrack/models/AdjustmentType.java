package com.apv.chronotrack.models;

/** Whether a pay adjustment adds to what a worker is paid or takes away from it. */
public enum AdjustmentType {
    /** Other income: tips, a bonus, a reimbursement paid with the wages. */
    EARNING,
    /** An amount taken off the pay: an advance, a uniform, a loan repayment. */
    DEDUCTION
}
