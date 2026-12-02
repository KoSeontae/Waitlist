package com.example.waitlist.notification;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "notification")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notification {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private NotificationType type;

	@Column(name = "slot_id")
	private Long slotId;

	@Column(name = "waitlist_entry_id")
	private Long waitlistEntryId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private NotificationChannel channel;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private NotificationStatus status;

	@Column(name = "retry_count", nullable = false)
	private int retryCount;

	@Column(name = "read_at")
	private Instant readAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** 앱 내 알림은 저장되는 것으로 전달이 끝난다. 문자는 발송될 때까지 PENDING이다. */
	public static Notification create(Long userId, NotificationType type, Long slotId, Long waitlistEntryId,
			Instant now) {
		Notification notification = new Notification();
		notification.userId = userId;
		notification.type = type;
		notification.slotId = slotId;
		notification.waitlistEntryId = waitlistEntryId;
		notification.channel = type.getChannel();
		notification.status = notification.channel == NotificationChannel.IN_APP ? NotificationStatus.SENT
				: NotificationStatus.PENDING;
		notification.createdAt = now;
		return notification;
	}

	public void markRead(Instant now) {
		if (readAt == null) {
			readAt = now;
		}
	}

}
