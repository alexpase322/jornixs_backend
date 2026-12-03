package com.apv.chronotrack.models;
import com.fasterxml.jackson.annotation.JsonBackReference;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@Entity
@Table(name = "time_logs")
public class TimeLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false)
    private EventType eventType;

    @Column(nullable = false)
    private LocalDateTime timestamp;

    // Relación: Muchos TimeLogs pertenecen a un Usuario
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    @JsonBackReference("user-timelogs") // <-- AÑADIR
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "work_week_id", nullable = false) // Cada TimeLog debe pertenecer a una WorkWeek
    @JsonBackReference("week-timelogs")
    private WorkWeek workWeek;

    // Workplace the worker was assigned to when the event was recorded. Kept as a plain id and
    // name (no foreign key) so the history survives a workplace being renamed or deleted.
    // Null on events recorded before this column existed.
    @Column(name = "work_location_id")
    private Long workLocationId;

    @Column(name = "work_location_name")
    private String workLocationName;
}
