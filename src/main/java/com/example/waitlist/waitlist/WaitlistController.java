package com.example.waitlist.waitlist;


import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.example.waitlist.global.page.CursorPage;
import com.example.waitlist.global.page.PageParams;
import com.example.waitlist.global.security.AuthUser;
import com.example.waitlist.reservation.ReservationDtos.ReservationResponse;
import com.example.waitlist.waitlist.WaitlistDtos.WaitlistResponse;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class WaitlistController {

	private final WaitlistService waitlistService;

	@PostMapping("/slots/{slotId}/waitlist")
	@ResponseStatus(HttpStatus.CREATED)
	public WaitlistResponse apply(@PathVariable Long slotId, @AuthenticationPrincipal AuthUser user) {
		return waitlistService.apply(slotId, user.id());
	}

	@DeleteMapping("/waitlist/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@PathVariable Long id, @AuthenticationPrincipal AuthUser user) {
		waitlistService.cancel(id, user.id());
	}

	@PostMapping("/waitlist/{id}/accept")
	public ReservationResponse accept(@PathVariable Long id, @AuthenticationPrincipal AuthUser user) {
		return waitlistService.accept(id, user.id());
	}

	@PostMapping("/waitlist/{id}/decline")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void decline(@PathVariable Long id, @AuthenticationPrincipal AuthUser user) {
		waitlistService.decline(id, user.id());
	}

	@GetMapping("/me/waitlist")
	public CursorPage<WaitlistResponse> listMine(@AuthenticationPrincipal AuthUser user,
			@ParameterObject PageParams page) {
		return waitlistService.listMine(user.id(), page);
	}

}
