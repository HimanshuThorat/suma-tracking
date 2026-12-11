package com.sumasoft.tracking.attendance;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Step 48: who is really on shift.
 *   POST /api/attendance/me/pulse                         {active, visible} every minute from each open page
 *   GET  /api/attendance/live?date=2026-12-11             live shift board (Super Admin / ATTENDANCE_VIEW)
 *   GET  /api/attendance/activity/{userId}?date=...       one person's day with gaps
 *   GET  /api/attendance/activity/{userId}/download?from&to   Excel: every day and every gap
 */
@RestController
@RequestMapping("/api/attendance")
public class ShiftWatchController {

    private final ShiftWatchService service;

    public ShiftWatchController(ShiftWatchService service) {
        this.service = service;
    }

    @PostMapping("/me/pulse")
    public Map<String, Object> pulse(@RequestBody(required = false) ShiftWatchService.PulseForm form) {
        return service.pulse(form);
    }

    @GetMapping("/live")
    public ShiftWatchService.Live live(@RequestParam(required = false) String date) {
        return service.live(date);
    }

    @GetMapping("/activity/{userId}")
    public ShiftWatchService.LiveRow person(@PathVariable long userId, @RequestParam(required = false) String date) {
        return service.person(userId, date);
    }

    @GetMapping("/activity/{userId}/download")
    public ResponseEntity<byte[]> download(@PathVariable long userId, @RequestParam(required = false) String from,
                                           @RequestParam(required = false) String to) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"activity-" + userId + "-" + (from == null ? "" : from) + ".xlsx\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(service.report(userId, from, to));
    }
}
