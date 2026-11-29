package com.example.waitlist.reservation;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

	@EntityGraph(attributePaths = "user")
	List<Reservation> findBySlotIdOrderByCreatedAtAscIdAsc(Long slotId);

	int countBySlotIdAndStatus(Long slotId, ReservationStatus status);

	boolean existsBySlotIdAndUserIdAndStatus(Long slotId, Long userId, ReservationStatus status);

	List<Reservation> findByUserIdOrderByCreatedAtDescIdDesc(Long userId);

	Optional<Reservation> findByWaitlistEntryId(Long waitlistEntryId);

	/** 엔티티를 읽지 않고 회차 id만 조회한다. 회차 버전을 먼저 읽기 위해 쓴다. */
	@Query("select r.slot.id from Reservation r where r.id = :id")
	Optional<Long> findSlotId(@Param("id") Long id);

}
