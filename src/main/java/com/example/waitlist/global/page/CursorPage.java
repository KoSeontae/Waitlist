package com.example.waitlist.global.page;

import java.util.List;
import java.util.function.Function;

/** 목록 API의 한 페이지. 다음 페이지가 없으면 {@code nextCursor}는 null이다. */
public record CursorPage<T>(List<T> items, String nextCursor) {

	/**
	 * @param fetched {@link PageParams#fetchLimit()}만큼 읽은 결과
	 * @param position 항목의 정렬 위치
	 * @param toItems 이번 페이지에 담을 항목들을 한 번에 응답으로 바꾼다
	 */
	public static <E, T> CursorPage<T> of(List<E> fetched, PageParams params, Function<E, Cursor> position,
			Function<List<E>, List<T>> toItems) {
		boolean hasNext = fetched.size() > params.size();
		List<E> page = hasNext ? fetched.subList(0, params.size()) : fetched;
		String nextCursor = hasNext ? position.apply(page.getLast()).encode() : null;
		return new CursorPage<>(toItems.apply(page), nextCursor);
	}

}
