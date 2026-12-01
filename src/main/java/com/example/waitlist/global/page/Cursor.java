package com.example.waitlist.global.page;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;

import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;

/**
 * 목록에서 다음 페이지가 시작하는 위치. 마지막으로 본 항목의 정렬 시각과 id다. 시각이 같은 항목은 id로 순서를
 * 정한다. 호출하는 쪽에는 내용을 약속하지 않는 문자열로 전달한다.
 */
public record Cursor(Instant time, long id) {

	// DB의 시각 범위를 넘는 값은 받지 않는다
	private static final Instant LATEST = Instant.parse("9999-12-31T00:00:00Z");

	/** 최신순 목록의 첫 페이지 위치. 모든 항목보다 앞선다. */
	public static Cursor newest() {
		return new Cursor(LATEST, Long.MAX_VALUE);
	}

	public String encode() {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString((time + "_" + id).getBytes(StandardCharsets.UTF_8));
	}

	static Cursor decode(String value) {
		try {
			String[] parts = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("_", -1);
			if (parts.length != 2) {
				throw new BusinessException(ErrorCode.VALIDATION_FAILED);
			}
			Instant time = Instant.parse(parts[0]);
			if (time.isBefore(Instant.EPOCH) || time.isAfter(LATEST)) {
				throw new BusinessException(ErrorCode.VALIDATION_FAILED);
			}
			return new Cursor(time, Long.parseLong(parts[1]));
		}
		catch (IllegalArgumentException | DateTimeParseException e) {
			throw new BusinessException(ErrorCode.VALIDATION_FAILED);
		}
	}

}
