package com.example.waitlist.notification;


import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;
import com.example.waitlist.global.page.Cursor;
import com.example.waitlist.global.page.CursorPage;
import com.example.waitlist.global.page.PageParams;
import com.example.waitlist.global.time.DbTime;
import com.example.waitlist.notification.NotificationDtos.NotificationResponse;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class NotificationService {

	private final NotificationRepository notificationRepository;
	private final DbTime dbTime;

	@Transactional(readOnly = true)
	public CursorPage<NotificationResponse> listMine(Long userId, PageParams page) {
		Cursor before = page.cursorOr(Cursor.newest());
		return CursorPage.of(
				notificationRepository.findPage(userId, NotificationChannel.IN_APP, before.time(), before.id(),
						page.fetchLimit()),
				page, notification -> new Cursor(notification.getCreatedAt(), notification.getId()),
				notifications -> notifications.stream().map(NotificationResponse::from).toList());
	}

	@Transactional
	public NotificationResponse markRead(Long notificationId, Long userId) {
		Notification notification = notificationRepository.findById(notificationId)
				.orElseThrow(() -> new BusinessException(ErrorCode.NOTIFICATION_NOT_FOUND));
		if (!notification.getUserId().equals(userId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		notification.markRead(dbTime.now());
		return NotificationResponse.from(notification);
	}

}
