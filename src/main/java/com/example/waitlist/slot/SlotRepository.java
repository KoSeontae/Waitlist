package com.example.waitlist.slot;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

/**
 * 점유 수와 대기 수({@code occupied_count}, {@code waiting_count})는 {@link Slot}에 매핑하지 않고 아래 쿼리로만
 * 읽고 바꾼다. 엔티티 저장이 오래된 값으로 덮어쓰지 않게 하기 위해서다.
 */
public interface SlotRepository extends JpaRepository<Slot, Long> {

	/**
	 * (시작 시각, id)가 주어진 위치보다 뒤인 회차를 빠른 순으로 읽는다. 두 값을 묶어 비교해야 인덱스에서 시작
	 * 위치를 바로 찾는다.
	 */
	@Query("""
			select s from Slot s
			where (s.startAt, s.id) > (:startAt, :id)
			order by s.startAt, s.id
			""")
	List<Slot> findPageAfter(@Param("startAt") Instant startAt, @Param("id") long id, Limit limit);

	/** 운영자의 회차 중 (시작 시각, id)가 주어진 위치보다 앞선 것을 늦은 순으로 읽는다. */
	@Query("""
			select s from Slot s
			where s.owner.id = :ownerId and (s.startAt, s.id) < (:startAt, :id)
			order by s.startAt desc, s.id desc
			""")
	List<Slot> findOwnedPageBefore(@Param("ownerId") Long ownerId, @Param("startAt") Instant startAt,
			@Param("id") long id, Limit limit);

	boolean existsByIdAndOwnerId(Long id, Long ownerId);

	/** 회차 행을 커밋까지 잠그고 읽는다({@code for no key update}). */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select s from Slot s where s.id = :id")
	Optional<Slot> findByIdForUpdate(@Param("id") Long id);

	/** 바로 예약할 수 있는 상태면 점유 수를 1 늘린다. 1을 반환하면 성공이며 회차 행은 커밋까지 잠긴다. */
	@Modifying(flushAutomatically = true)
	@Query(value = """
			update slot set occupied_count = occupied_count + 1
			where id = :id
			  and not blocked_manual and not blocked_over_capacity
			  and start_at - offer_stop_before_min * interval '1 minute' > clock_timestamp()
			  and waiting_count = 0 and occupied_count < capacity
			""", nativeQuery = true)
	int occupySeatIfAvailable(@Param("id") Long id);

	/** 대기할 수 있는 상태(마감됐고 대기열에 여유가 있음)면 대기 수를 1 늘린다. */
	@Modifying(flushAutomatically = true)
	@Query(value = """
			update slot set waiting_count = waiting_count + 1
			where id = :id
			  and not blocked_manual and not blocked_over_capacity
			  and start_at - offer_stop_before_min * interval '1 minute' > clock_timestamp()
			  and (waiting_count > 0 or occupied_count >= capacity) and waiting_count < waitlist_limit
			""", nativeQuery = true)
	int joinWaitlistIfFull(@Param("id") Long id);

	/** 상태 전이에 성공한 만큼 수를 더하거나 뺀다. 회차 행은 커밋까지 잠긴다. */
	@Modifying(flushAutomatically = true)
	@Query(value = """
			update slot set occupied_count = occupied_count + :occupied, waiting_count = waiting_count + :waiting
			where id = :id
			""", nativeQuery = true)
	void addCounts(@Param("id") Long id, @Param("occupied") int occupied, @Param("waiting") int waiting);

	/** 여러 회차의 저장된 수를 한 번에 읽는다. 항상 DB의 현재 값이다. */
	@Query(value = """
			select id as "id", occupied_count as "occupied", waiting_count as "waiting"
			from slot where id in (:ids)
			""", nativeQuery = true)
	List<SlotCounts> findCounts(@Param("ids") Collection<Long> ids);

	/** 아직 시작하지 않은 회차만 저장된 수를 읽는다. 캐시에 담은 뒤 시작한 회차를 빼는 데도 쓴다. */
	@Query(value = """
			select id as "id", occupied_count as "occupied", waiting_count as "waiting"
			from slot where id in (:ids) and start_at > statement_timestamp()
			""", nativeQuery = true)
	List<SlotCounts> findUpcomingCounts(@Param("ids") Collection<Long> ids);

	/** 항상 DB의 현재 값을 읽는다. */
	@Query(value = """
			select blocked_manual or blocked_over_capacity as "blocked",
			       start_at - offer_stop_before_min * interval '1 minute' <= clock_timestamp() as "closed",
			       capacity as "capacity", waitlist_limit as "waitlistLimit",
			       occupied_count as "occupied", waiting_count as "waiting"
			from slot where id = :id
			""", nativeQuery = true)
	Optional<SlotSeats> findSeats(@Param("id") Long id);

}
