package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.PlatformNote;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlatformNoteRepository extends JpaRepository<PlatformNote, Long> {

    List<PlatformNote> findByCompanyIdOrderByIdDesc(Long companyId);
}
