package com.example.waitlist.waitlist;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WaitlistEntryRepository extends JpaRepository<WaitlistEntry, Long> {

	@EntityGraph(attributePaths = "user")
	List<WaitlistEntry> findBySlotIdAndStatusInOrderByCreatedAtAscIdAsc(Long slotId,
			Collection<WaitlistStatus> statuses);

	@EntityGraph(attributePaths = "user")
	List<WaitlistEntry> findBySlotIdAndOfferedAtIsNotNullOrderByOfferedAtAscIdAsc(Long slotId);

	/**
	 * 사용자가 회차에 확정 예약이나 활성 대기를 갖고 있는지 확인한다. 수락은 대기를 예약으로 바꾸므로, 두 테이블을
	 * 한 문장으로 읽어야 그 사이에 커밋된 수락을 놓치지 않는다.
	 */
	@Query(value = """
			select exists (select 1 from waitlist_entry
			               where slot_id = :slotId and user_id = :userId and status in ('WAITING', 'OFFERED'))
			    or exists (select 1 from reservation
			               where slot_id = :slotId and user_id = :userId and status = 'CONFIRMED')
			""", nativeQuery = true)
	boolean existsActiveParticipation(@Param("slotId") Long slotId, @Param("userId") Long userId);

	/** 사용자의 대기 중 (신청 시각, id)가 주어진 위치보다 앞선 것을 최신순으로 읽는다. 응답에 회차의 제목이 필요하다. */
	@EntityGraph(attributePaths = "slot")
	@Query("""
			select w from WaitlistEntry w
			where w.user.id = :userId and (w.createdAt, w.id) < (:createdAt, :id)
			order by w.createdAt desc, w.id desc
			""")
	List<WaitlistEntry> findPageByUser(@Param("userId") Long userId, @Param("createdAt") Instant createdAt,
			@Param("id") long id, Limit limit);

	/** 만료 전의 기회만 수락한다. 수락, 거절, 만료 처리가 겹쳐도 한 쪽만 상태를 바꾼다. */
	@Modifying(flushAutomatically = true)
	@Query("""
			update WaitlistEntry w set w.status = com.example.waitlist.waitlist.WaitlistStatus.ACCEPTED,
			  w.resolvedAt = :now
			where w.id = :id and w.status = com.example.waitlist.waitlist.WaitlistStatus.OFFERED
			  and w.expiresAt > :now
			""")
	int acceptIfOffered(@Param("id") Long id, @Param("now") Instant now);

	@Modifying(flushAutomatically = true)
	@Query("""
			update WaitlistEntry w set w.status = com.example.waitlist.waitlist.WaitlistStatus.CANCELED,
			  w.resolvedAt = :now
			where w.id = :id and w.status = com.example.waitlist.waitlist.WaitlistStatus.OFFERED
			""")
	int declineIfOffered(@Param("id") Long id, @Param("now") Instant now);

	@Modifying(flushAutomatically = true)
	@Query("""
			update WaitlistEntry w set w.status = com.example.waitlist.waitlist.WaitlistStatus.EXPIRED,
			  w.resolvedAt = :now
			where w.id = :id and w.status = com.example.waitlist.waitlist.WaitlistStatus.OFFERED
			  and w.expiresAt <= :now
			""")
	int expireIfDue(@Param("id") Long id, @Param("now") Instant now);

	@Modifying(flushAutomatically = true)
	@Query("""
			update WaitlistEntry w set w.expiresAt = :expiresAt
			where w.id = :id and w.status = com.example.waitlist.waitlist.WaitlistStatus.OFFERED
			  and w.expiresAt > :expiresAt
			""")
	int shortenExpiryIfOffered(@Param("id") Long id, @Param("expiresAt") Instant expiresAt);

	/** 회차의 승계 중단 시각이 바뀌면 대기 중인 항목에 복사한 값을 바꾼다. 회차를 잠근 처리만 호출한다. */
	@Modifying(flushAutomatically = true)
	@Query("""
			update WaitlistEntry w set w.offerStopAt = :offerStopAt
			where w.slot.id = :slotId and w.status = com.example.waitlist.waitlist.WaitlistStatus.WAITING
			""")
	void moveOfferStop(@Param("slotId") Long slotId, @Param("offerStopAt") Instant offerStopAt);

	/** 영속성 컨텍스트에 읽어 둔 값이 아니라 DB의 현재 상태를 조회한다. */
	@Query("select w.status from WaitlistEntry w where w.id = :id")
	WaitlistStatus findStatus(@Param("id") Long id);

	/** 엔티티를 읽지 않고 회차 id만 조회한다. 회차를 잠근 뒤에 엔티티를 읽기 위해 쓴다. */
	@Query("select w.slot.id from WaitlistEntry w where w.id = :id")
	Optional<Long> findSlotId(@Param("id") Long id);

	List<WaitlistEntry> findBySlotIdAndStatusOrderByCreatedAtAscIdAsc(Long slotId, WaitlistStatus status,
			Pageable pageable);

	List<WaitlistEntry> findBySlotIdAndStatus(Long slotId, WaitlistStatus status);

	List<WaitlistEntry> findBySlotIdAndStatusAndExpiresAtLessThanEqual(Long slotId, WaitlistStatus status,
			Instant expiresAt);

	/** 대기 중인 항목들의 순번을 한 번에 구한다. 순번은 같은 회차에서 먼저 대기한 항목 수에 1을 더한 값이다. */
	@Query("""
			select w.id as id, count(a.id) + 1 as position
			from WaitlistEntry w
			left join WaitlistEntry a on a.slot = w.slot
			  and a.status = com.example.waitlist.waitlist.WaitlistStatus.WAITING
			  and (a.createdAt < w.createdAt or (a.createdAt = w.createdAt and a.id < w.id))
			where w.id in :ids
			group by w.id
			""")
	List<WaitlistPosition> findPositions(@Param("ids") Collection<Long> ids);

	// 아래 두 쿼리는 만료 처리가 10초마다 실행한다.
	// - 호출할 때마다 값이 달라지는 clock_timestamp()는 인덱스에서 범위를 정하는 데 쓸 수 없어 문장 시작 시각과 비교한다.
	// - 같은 회차가 여러 번 나올 수 있고 호출하는 쪽이 중복을 없앤다. distinct를 쓰면 대상이 없어도 DB가 중복 제거를
	//   준비하는 데 시간이 든다.
	@Query(value = """
			select slot_id from waitlist_entry
			where status = 'OFFERED' and expires_at <= statement_timestamp()
			""", nativeQuery = true)
	List<Number> findSlotIdsWithExpiredOffers();

	@Query(value = """
			select slot_id from waitlist_entry
			where status = 'WAITING' and offer_stop_at <= statement_timestamp()
			""", nativeQuery = true)
	List<Number> findSlotIdsPastOfferStop();

}
