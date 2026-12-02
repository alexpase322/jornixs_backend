package com.apv.chronotrack.models;

/** How a worker is classified for tax purposes. A null value on a user means CONTRACTOR_1099. */
public enum WorkerType {
    CONTRACTOR_1099,
    EMPLOYEE_W2
}
