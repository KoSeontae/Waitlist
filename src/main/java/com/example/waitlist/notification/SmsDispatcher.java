package com.example.waitlist.notification;

import org.springframework.stereotype.Service;

import com.example.waitlist.user.User;
import com.example.waitlist.user.UserRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 커밋된 PENDING 문자를 보낸다. 외부 호출 동안 커넥션을 잡지 않도록 이 클래스에는 트랜잭션을 걸지 않고, 조회와 결과 기록이
 * 각각 짧은 트랜잭션으로 실행된다. 발송 후 기록 전에 앱이 종료되면 다음 실행에서 다시 보낸다(최소 한 번 발송).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SmsDispatcher {

	static final int BATCH_SIZE = 100;

	private final NotificationRepository notificationRepository;
	private final UserRepository userRepository;
	private final SmsDelivery smsDelivery;

	public int dispatchPending() {
		int processed = 0;
		for (Notification notification : notificationRepository.findPendingSms(BATCH_SIZE)) {
			try {
				dispatch(notification);
				processed++;
			}
			catch (RuntimeException e) {
				log.warn("알림 {} 발송 처리에 실패했습니다. 다음 실행에서 다시 시도합니다", notification.getId(), e);
			}
		}
		return processed;
	}

	private void dispatch(Notification notification) {
		String phone = userRepository.findById(notification.getUserId()).map(User::getPhone).orElse(null);
		SmsDelivery.Result result = smsDelivery.deliver(phone, notification.getType().getMessage());
		notificationRepository.recordDelivery(notification.getId(),
				result.success() ? NotificationStatus.SENT : NotificationStatus.FAILED, result.retryCount());
	}

}
