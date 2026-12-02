package com.example.waitlist.reservation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

	@EntityGraph(attributePaths = "user")
	List<Reservation> findBySlotIdOrderByCreatedAtAscIdAsc(Long slotId);

	/**
	 * 사용자의 예약 중 (신청 시각, id)가 주어진 위치보다 앞선 것을 최신순으로 읽는다. 응답에 회차의 제목과 시작
	 * 시각이 필요해 함께 읽는다.
	 */
	@EntityGraph(attributePaths = "slot")
	@Query("""
			select r from Reservation r
			where r.user.id = :userId and (r.createdAt, r.id) < (:createdAt, :id)
			order by r.createdAt desc, r.id desc
			""")
	List<Reservation> findPageByUser(@Param("userId") Long userId, @Param("createdAt") Instant createdAt,
			@Param("id") long id, Limit limit);

	Optional<Reservation> findByWaitlistEntryId(Long waitlistEntryId);

	/** 확정 상태일 때만 취소한다. 같은 예약을 동시에 취소해도 한 요청만 1을 받는다. */
	@Modifying(flushAutomatically = true)
	@Query("""
			update Reservation r set r.status = com.example.waitlist.reservation.ReservationStatus.CANCELED,
			  r.canceledBy = :by, r.canceledAt = :now
			where r.id = :id and r.status = com.example.waitlist.reservation.ReservationStatus.CONFIRMED
			""")
	int cancelIfConfirmed(@Param("id") Long id, @Param("by") CanceledBy by, @Param("now") Instant now);

	/** 엔티티를 읽지 않고 회차 id만 조회한다. 회차를 잠근 뒤에 엔티티를 읽기 위해 쓴다. */
	@Query("select r.slot.id from Reservation r where r.id = :id")
	Optional<Long> findSlotId(@Param("id") Long id);

}
