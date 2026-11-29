package com.example.waitlist.slot;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

public interface SlotRepository extends JpaRepository<Slot, Long> {

	List<Slot> findByStartAtAfterOrderByStartAtAsc(Instant startAt, Pageable pageable);

	List<Slot> findByOwnerIdOrderByStartAtDesc(Long ownerId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select s from Slot s where s.id = :id")
	Optional<Slot> findByIdForUpdate(@Param("id") Long id);

}
