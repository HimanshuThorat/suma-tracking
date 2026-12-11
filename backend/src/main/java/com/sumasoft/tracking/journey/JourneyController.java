package com.sumasoft.tracking.journey;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * Step 48: People Journey (onboarding and offboarding).
 *   GET  /api/journey?q&filter=ALL|ACTIVE|NEW|NOTICE|LEFT     list + summary
 *   GET  /api/journey/export                                  Excel of everybody (joining, exit, projects)
 *   GET  /api/journey/{userId}                                one person's whole record
 *   PUT  /api/journey/{userId}/profile                        joining date, type, probation, onboarding checklist
 *   POST /api/journey/{userId}/exit                           start exit {resignedOn, lastWorkingDay, exitType, exitReason}
 *   PUT  /api/journey/{userId}/offboarding                    offboarding checklist, rehire, reason
 *   POST /api/journey/{userId}/exit/complete                  account off, removed from teams
 *   POST /api/journey/{userId}/exit/cancel
 *   POST /api/journey/{userId}/rejoin                         {joinedOn}
 *   POST /api/journey/{userId}/events                         {date, kind, title, detail}
 */
@RestController
@RequestMapping("/api/journey")
public class JourneyController {

    private final JourneyService service;

    public JourneyController(JourneyService service) {
        this.service = service;
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String q, @RequestParam(required = false) String filter) {
        return service.list(q, filter);
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"people-journey-" + LocalDate.now(JourneyService.ZONE) + ".xlsx\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(service.exportAll());
    }

    @GetMapping("/{userId}")
    public Map<String, Object> person(@PathVariable long userId) {
        return service.person(userId);
    }

    @PutMapping("/{userId}/profile")
    public Map<String, Object> profile(@PathVariable long userId, @RequestBody JourneyService.ProfileForm form) {
        return service.saveProfile(userId, form);
    }

    @PostMapping("/{userId}/exit")
    public Map<String, Object> exit(@PathVariable long userId, @RequestBody JourneyService.NoticeForm form) {
        return service.startExit(userId, form);
    }

    @PutMapping("/{userId}/offboarding")
    public Map<String, Object> offboarding(@PathVariable long userId, @RequestBody JourneyService.OffboardForm form) {
        return service.saveOffboarding(userId, form);
    }

    @PostMapping("/{userId}/exit/complete")
    public Map<String, Object> complete(@PathVariable long userId) {
        return service.completeExit(userId);
    }

    @PostMapping("/{userId}/exit/cancel")
    public Map<String, Object> cancel(@PathVariable long userId) {
        return service.cancelExit(userId);
    }

    @PostMapping("/{userId}/rejoin")
    public Map<String, Object> rejoin(@PathVariable long userId, @RequestBody JourneyService.RejoinForm form) {
        return service.rejoin(userId, form);
    }

    @PostMapping("/{userId}/events")
    public Map<String, Object> event(@PathVariable long userId, @RequestBody JourneyService.EventForm form) {
        return service.addEvent(userId, form);
    }
}
