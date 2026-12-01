package com.example.waitlist.slot;

import java.time.Instant;

/** 회차 정보 중 점유 수와 대기 수를 뺀 것. 목록 캐시에 담아 여러 요청이 함께 읽으므로 바꿀 수 없는 값만 둔다. */
record SlotInfo(
		Long id,
		Long ownerId,
		String title,
		Instant startAt,
		int capacity,
		boolean blockedManual,
		boolean blockedOverCapacity,
		int acceptLimitMin,
		int waitlistLimit,
		int cancelBeforeMin,
		int offerStopBeforeMin) {

	static SlotInfo from(Slot slot) {
		// 소유자는 id만 읽어 지연 로딩을 일으키지 않는다
		return new SlotInfo(slot.getId(), slot.getOwner().getId(), slot.getTitle(), slot.getStartAt(),
				slot.getCapacity(), slot.isBlockedManual(), slot.isBlockedOverCapacity(), slot.getAcceptLimitMin(),
				slot.getWaitlistLimit(), slot.getCancelBeforeMin(), slot.getOfferStopBeforeMin());
	}

	boolean blocked() {
		return blockedManual || blockedOverCapacity;
	}

}
