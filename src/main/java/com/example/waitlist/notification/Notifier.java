package com.example.waitlist.notification;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.example.waitlist.global.time.DbTime;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class Notifier {

	private final NotificationRepository notificationRepository;
	private final DbTime dbTime;

	/**
	 * 호출자의 트랜잭션에서 알림을 저장한다(아웃박스). 상태 변경과 함께 커밋되거나 함께 롤백되고, 커넥션을 더 쓰지 않는다.
	 * 외부 발송이 필요한 알림은 PENDING으로 남고 {@link SmsDispatcher}가 커밋 이후에 보낸다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void notify(Long userId, NotificationType type, Long slotId, Long waitlistEntryId) {
		notificationRepository.save(Notification.create(userId, type, slotId, waitlistEntryId, dbTime.now()));
	}

}
