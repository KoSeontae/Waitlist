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

	/** 커밋할 때 버전을 확인하고 올린다. 회차 행의 값을 바꾸지 않은 트랜잭션도 마찬가지다. */
	@Lock(LockModeType.OPTIMISTIC_FORCE_INCREMENT)
	@Query("select s from Slot s where s.id = :id")
	Optional<Slot> findByIdForChange(@Param("id") Long id);

}
