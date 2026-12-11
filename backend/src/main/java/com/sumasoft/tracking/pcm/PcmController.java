package com.sumasoft.tracking.pcm;

import com.sumasoft.tracking.pcm.PcmService.AllocationForm;
import com.sumasoft.tracking.pcm.PcmService.CostForm;
import com.sumasoft.tracking.pcm.PcmService.ExpenseForm;
import com.sumasoft.tracking.pcm.PcmService.FinanceForm;
import com.sumasoft.tracking.pcm.PcmService.Overview;
import com.sumasoft.tracking.pcm.PcmService.Person;
import com.sumasoft.tracking.pcm.PcmService.ProjectDetail;
import com.sumasoft.tracking.pcm.PcmService.Settings;
import com.sumasoft.tracking.pcm.PcmService.SetupRow;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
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
 * Step 47: PCM - Project Cost Management. Every call checks that the caller is the Super Admin
 * (in PcmService), so no role or permission can open it. Answers are never cached by the browser.
 *
 *   GET    /api/pcm/overview?from=2026-04&to=2027-03     company dashboard
 *   GET    /api/pcm/projects                             all projects with their set-up state
 *   GET    /api/pcm/projects/{id}?from&to                one project: billing, team, expenses, month by month
 *   PUT    /api/pcm/projects/{id}/finance                how the client is billed
 *   POST   /api/pcm/projects/{id}/allocations            add a person
 *   POST   /api/pcm/projects/{id}/allocations/import     add the people assigned in Project Management
 *   PUT    /api/pcm/allocations/{id}                     change share of time / months
 *   DELETE /api/pcm/allocations/{id}                     remove (kept in history)
 *   POST   /api/pcm/projects/{id}/expenses               add an expense
 *   DELETE /api/pcm/expenses/{id}                        remove (kept in history)
 *   GET    /api/pcm/people                               monthly cost of every active person
 *   POST   /api/pcm/people/{userId}/costs                set a monthly cost from a month onwards
 *   GET    /api/pcm/settings, PUT /api/pcm/settings      overhead %, target margin %, GST %, working days, hours
 */
@RestController
@RequestMapping("/api/pcm")
public class PcmController {

    private final PcmService service;

    public PcmController(PcmService service) {
        this.service = service;
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @GetMapping("/overview")
    public ResponseEntity<Overview> overview(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return noStore(service.overview(from, to));
    }

    @GetMapping("/projects")
    public ResponseEntity<List<SetupRow>> projects() {
        return noStore(service.projects());
    }

    @GetMapping("/projects/{id}")
    public ResponseEntity<ProjectDetail> project(@PathVariable long id, @RequestParam(required = false) String from,
                                                 @RequestParam(required = false) String to) {
        return noStore(service.project(id, from, to));
    }

    @PutMapping("/projects/{id}/finance")
    public Map<String, Object> finance(@PathVariable long id, @RequestBody FinanceForm form) {
        return service.saveFinance(id, form);
    }

    @PostMapping("/projects/{id}/allocations")
    public Map<String, Object> addAllocation(@PathVariable long id, @RequestBody AllocationForm form) {
        return service.addAllocation(id, form);
    }

    @PostMapping("/projects/{id}/allocations/import")
    public Map<String, Object> importTeam(@PathVariable long id) {
        return service.importTeam(id);
    }

    @PutMapping("/allocations/{id}")
    public Map<String, Object> updateAllocation(@PathVariable long id, @RequestBody AllocationForm form) {
        return service.updateAllocation(id, form);
    }

    @DeleteMapping("/allocations/{id}")
    public Map<String, Object> removeAllocation(@PathVariable long id) {
        return service.removeAllocation(id);
    }

    @PostMapping("/projects/{id}/expenses")
    public Map<String, Object> addExpense(@PathVariable long id, @RequestBody ExpenseForm form) {
        return service.addExpense(id, form);
    }

    @DeleteMapping("/expenses/{id}")
    public Map<String, Object> removeExpense(@PathVariable long id) {
        return service.removeExpense(id);
    }

    @GetMapping("/people")
    public ResponseEntity<List<Person>> people() {
        return noStore(service.people());
    }

    @PostMapping("/people/{userId}/costs")
    public Map<String, Object> setCost(@PathVariable long userId, @RequestBody CostForm form) {
        return service.setCost(userId, form);
    }

    @GetMapping("/currencies")
    public ResponseEntity<List<PcmService.Currency>> currencies() {
        return noStore(service.currencies());
    }

    @PostMapping("/currencies")
    public List<PcmService.Currency> saveCurrency(@RequestBody PcmService.CurrencyForm form) {
        return service.saveCurrency(form);
    }

    @PostMapping("/currencies/refresh")
    public Map<String, Object> refreshRates() {
        return service.refreshRates();
    }

    @GetMapping("/settings")
    public ResponseEntity<Settings> settings() {
        return noStore(service.getSettings());
    }

    @PutMapping("/settings")
    public Settings saveSettings(@RequestBody Settings form) {
        return service.saveSettings(form);
    }
}
