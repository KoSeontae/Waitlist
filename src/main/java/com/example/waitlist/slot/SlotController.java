package com.example.waitlist.slot;


import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.waitlist.global.page.CursorPage;
import com.example.waitlist.global.page.PageParams;
import com.example.waitlist.slot.SlotDtos.SlotResponse;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/slots")
@RequiredArgsConstructor
public class SlotController {

	private final SlotService slotService;

	@GetMapping
	public CursorPage<SlotResponse> list(@ParameterObject PageParams page) {
		return slotService.listUpcoming(page);
	}

	@GetMapping("/{id}")
	public SlotResponse get(@PathVariable Long id) {
		return slotService.get(id);
	}

}
