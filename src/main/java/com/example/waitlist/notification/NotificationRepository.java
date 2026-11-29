package com.example.waitlist.notification;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

	List<Notification> findByUserIdAndChannelOrderByCreatedAtDescIdDesc(Long userId, NotificationChannel channel);

	/** 조건을 상수로 써야 부분 인덱스(ix_notification_pending_sms)를 쓸 수 있다. */
	@Query(value = """
			select * from notification
			where channel = 'SMS' and status = 'PENDING'
			order by id
			limit :limit
			""", nativeQuery = true)
	List<Notification> findPendingSms(@Param("limit") int limit);

	@Transactional
	@Modifying
	@Query("""
			update Notification n set n.status = :status, n.retryCount = :retryCount
			where n.id = :id and n.status = com.example.waitlist.notification.NotificationStatus.PENDING
			""")
	int recordDelivery(@Param("id") Long id, @Param("status") NotificationStatus status,
			@Param("retryCount") int retryCount);

}
