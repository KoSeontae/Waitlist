package com.example.waitlist.slot;

/** 회차 행에 저장된 점유 수(확정 예약과 진행 중인 기회의 합)와 대기 수. */
public interface SlotCounts {

	Long getId();

	int getOccupied();

	int getWaiting();

}
