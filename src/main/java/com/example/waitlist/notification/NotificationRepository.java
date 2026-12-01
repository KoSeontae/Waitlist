package com.example.waitlist.notification;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

	/** 사용자의 알림 중 (생성 시각, id)가 주어진 위치보다 앞선 것을 최신순으로 읽는다. */
	@Query("""
			select n from Notification n
			where n.userId = :userId and n.channel = :channel and (n.createdAt, n.id) < (:createdAt, :id)
			order by n.createdAt desc, n.id desc
			""")
	List<Notification> findPage(@Param("userId") Long userId, @Param("channel") NotificationChannel channel,
			@Param("createdAt") Instant createdAt, @Param("id") long id, Limit limit);

	/** 조건을 상수로 써야 부분 인덱스(ix_notification_pending_sms)를 쓸 수 있다. */
	@Query(value = """
			select * from notification
			where channel = 'SMS' and status = 'PENDING'
			order by id
			limit :limit
			""", nativeQuery = true)
	List<Notification> findPendingSms(@Param("limit") int limit);

	/** 발송을 기다리는 문자 수. 부분 인덱스(ix_notification_pending_sms)만 읽는다. */
	@Query(value = "select count(*) from notification where channel = 'SMS' and status = 'PENDING'",
			nativeQuery = true)
	long countPendingSms();

	@Transactional
	@Modifying
	@Query("""
			update Notification n set n.status = :status, n.retryCount = :retryCount
			where n.id = :id and n.status = com.example.waitlist.notification.NotificationStatus.PENDING
			""")
	int recordDelivery(@Param("id") Long id, @Param("status") NotificationStatus status,
			@Param("retryCount") int retryCount);

}
