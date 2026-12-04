package com.apv.chronotrack.repository;


import com.apv.chronotrack.models.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface TimeLogRepository extends JpaRepository<TimeLog, Long> {

    // The latest events up to a moment, newest first
    List<TimeLog> findTop100ByUserAndTimestampLessThanEqualOrderByTimestampDescIdDesc(User user, LocalDateTime until);

    List<TimeLog> findTop100ByUserAndTimestampGreaterThanEqualOrderByTimestampAscIdAsc(User user, LocalDateTime from);

    // Last event of each worker of the company who has not clocked out
    @Query("SELECT tl FROM TimeLog tl JOIN FETCH tl.user WHERE tl.user.company = :company AND tl.timestamp <= :now "
            + "AND tl.eventType <> com.apv.chronotrack.models.EventType.SALIDA AND NOT EXISTS ("
            + "SELECT later.id FROM TimeLog later WHERE later.user = tl.user AND later.timestamp <= :now "
            + "AND (later.timestamp > tl.timestamp OR (later.timestamp = tl.timestamp AND later.id > tl.id)))")
    List<TimeLog> findLastEventsOfOpenShifts(@Param("company") Company company, @Param("now") LocalDateTime now);

    @Query("SELECT COUNT(DISTINCT tl.user) FROM TimeLog tl WHERE tl.user.company = :company AND tl.timestamp BETWEEN :start AND :end")
    long countActiveWorkersBetween(@Param("company") Company company, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    // Every event of these work weeks
    @Query("SELECT tl FROM TimeLog tl WHERE tl.workWeek IN :weeks ORDER BY tl.user.id, tl.timestamp, tl.id")
    List<TimeLog> findByWorkWeeks(@Param("weeks") Collection<WorkWeek> weeks);

    @Query("SELECT tl FROM TimeLog tl WHERE tl.user = :user AND tl.workWeek IN :weeks ORDER BY tl.timestamp, tl.id")
    List<TimeLog> findByUserAndWorkWeeks(@Param("user") User user, @Param("weeks") Collection<WorkWeek> weeks);

    List<TimeLog> findByUserAndWorkWeekOrderByTimestampAsc(User user, WorkWeek workWeek);
}
