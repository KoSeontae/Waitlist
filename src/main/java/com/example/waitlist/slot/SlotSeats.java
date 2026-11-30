package com.example.waitlist.slot;

/** 회차 행에서 한 번에 읽은 자리 현황. 점유 수는 확정 예약과 진행 중인 기회의 합이다. */
public interface SlotSeats {

	boolean getBlocked();

	/** 승계 중단 시점이 지났는지 여부. */
	boolean getClosed();

	int getCapacity();

	int getWaitlistLimit();

	int getOccupied();

	int getWaiting();

}
