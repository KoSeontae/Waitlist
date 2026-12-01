package com.example.waitlist.global.page;

import org.springframework.data.domain.Limit;

/**
 * 목록 API의 조회 조건.
 *
 * @param cursor 앞 응답의 {@code nextCursor}. 없으면 첫 페이지
 * @param limit 한 페이지의 항목 수. 기본 20이며 1에서 100 사이로 맞춘다
 */
public record PageParams(String cursor, Integer limit) {

	private static final int DEFAULT_SIZE = 20;
	private static final int MAX_SIZE = 100;

	public int size() {
		return limit == null ? DEFAULT_SIZE : Math.clamp(limit, 1, MAX_SIZE);
	}

	/** 다음 페이지가 있는지 알 수 있도록 한 건을 더 읽는다. */
	public Limit fetchLimit() {
		return Limit.of(size() + 1);
	}

	/** 커서가 없으면 {@code first}를 쓴다. */
	public Cursor cursorOr(Cursor first) {
		return cursor == null || cursor.isBlank() ? first : Cursor.decode(cursor);
	}

}
