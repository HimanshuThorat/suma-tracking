package com.sumasoft.tracking.security;

import com.sumasoft.tracking.security.SecurityMonitorService.Activity;
import com.sumasoft.tracking.security.SecurityMonitorService.Alert;
import com.sumasoft.tracking.security.SecurityMonitorService.CleanupForm;
import com.sumasoft.tracking.security.SecurityMonitorService.Device;
import com.sumasoft.tracking.security.SecurityMonitorService.Storage;
import com.sumasoft.tracking.security.SecurityMonitorService.Summary;
import com.sumasoft.tracking.security.SecurityMonitorService.SwitchForm;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Login & Device Security (Step 45). Viewing needs SECURITY_MONITOR; actions are Super Admin only.
 *   GET  /api/security/summary
 *   GET  /api/security/activity?afterId=&filter=ALL|SUCCESS|FAILED|NEW_DEVICE&q=&limit=
 *   GET  /api/security/devices?status=TRUSTED|NEW|REVOKED&q=
 *   GET  /api/security/alerts?open=true
 *   POST /api/security/devices/{id}/revoke   {reason}
 *   POST /api/security/devices/{id}/trust
 *   POST /api/security/users/{id}/end-sessions
 *   POST /api/security/alerts/{id}/review    {note}
 *   PUT  /api/security/switches              {newDeviceOtp, geoLookup}
 * Step 46 (Super Admin, permanent):
 *   GET    /api/security/storage
 *   DELETE /api/security/devices/{id}
 *   DELETE /api/security/alerts/{id}
 *   POST   /api/security/cleanup             {what: HISTORY|CLOSED_ALERTS|ENDED_SESSIONS|REVOKED_DEVICES, olderThanDays}
 */
@RestController
@RequestMapping("/api/security")
public class SecurityMonitorController {

    private final SecurityMonitorService service;

    public SecurityMonitorController(SecurityMonitorService service) {
        this.service = service;
    }

    public record ReasonForm(@Size(max = 200, message = "Write at most 200 characters") String reason) {
    }

    public record NoteForm(@Size(max = 300, message = "Write at most 300 characters") String note) {
    }

    @GetMapping("/summary")
    public Summary summary() {
        return service.summary();
    }

    @GetMapping("/activity")
    public List<Activity> activity(@RequestParam(required = false) Long afterId, @RequestParam(required = false) String filter,
                                   @RequestParam(required = false) String q, @RequestParam(defaultValue = "100") int limit) {
        return service.activity(afterId, filter, q, limit);
    }

    @GetMapping("/devices")
    public List<Device> devices(@RequestParam(required = false) String status, @RequestParam(required = false) String q) {
        return service.devices(status, q);
    }

    @GetMapping("/alerts")
    public List<Alert> alerts(@RequestParam(defaultValue = "false") boolean open) {
        return service.alerts(open);
    }

    @PostMapping("/devices/{id}/revoke")
    public Device revoke(@PathVariable long id, @jakarta.validation.Valid @RequestBody ReasonForm form) {
        return service.revoke(id, form.reason());
    }

    @PostMapping("/devices/{id}/trust")
    public Device trust(@PathVariable long id) {
        return service.trust(id);
    }

    @PostMapping("/users/{id}/end-sessions")
    public Map<String, Object> endSessions(@PathVariable long id) {
        return service.endSessions(id);
    }

    @PostMapping("/alerts/{id}/review")
    public Alert review(@PathVariable long id, @jakarta.validation.Valid @RequestBody NoteForm form) {
        return service.review(id, form.note());
    }

    @PutMapping("/switches")
    public Summary switches(@RequestBody SwitchForm form) {
        return service.switches(form);
    }

    @GetMapping("/storage")
    public Storage storage() {
        return service.storage();
    }

    @DeleteMapping("/devices/{id}")
    public Map<String, Object> deleteDevice(@PathVariable long id) {
        return service.deleteDevice(id);
    }

    @DeleteMapping("/alerts/{id}")
    public Map<String, Object> deleteAlert(@PathVariable long id) {
        return service.deleteAlert(id);
    }

    @PostMapping("/cleanup")
    public Map<String, Object> cleanup(@RequestBody CleanupForm form) {
        return service.cleanup(form);
    }
}
