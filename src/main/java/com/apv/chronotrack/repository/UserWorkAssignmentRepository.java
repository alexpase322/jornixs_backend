package com.apv.chronotrack.repository; // O tu paquete

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface UserWorkAssignmentRepository extends JpaRepository<UserWorkLocationAssignment, Long> {
    // Busca la asignación activa actual para un usuario
    Optional<UserWorkLocationAssignment> findByUserAndIsCurrentTrue(User user);

    // Every assignment of the company's workers, oldest first, with the workplace loaded
    @Query("SELECT a FROM UserWorkLocationAssignment a JOIN FETCH a.workLocation "
            + "WHERE a.user.company = :company ORDER BY a.assignmentDate ASC, a.id ASC")
    List<UserWorkLocationAssignment> findByCompanyWithLocation(@Param("company") Company company);

    @Query("SELECT a FROM UserWorkLocationAssignment a JOIN FETCH a.workLocation "
            + "WHERE a.user = :user ORDER BY a.assignmentDate ASC, a.id ASC")
    List<UserWorkLocationAssignment> findByUserWithLocation(@Param("user") User user);
}
