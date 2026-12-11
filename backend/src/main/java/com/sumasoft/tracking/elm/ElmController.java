package com.sumasoft.tracking.elm;

import org.springframework.http.ContentDisposition;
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
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Step 50: Employee Lifecycle Management.
 *   GET  /api/elm?q&filter=ALL|ONBOARDING|ACTIVE|OFFBOARDING|INACTIVE    directory + counts
 *   GET  /api/elm/options                                                roles, managers, clients, projects
 *   POST /api/elm/employees                                              add a new employee (status ONBOARDING)
 *   GET  /api/elm/employees/{id}                                         everything about one employee
 *   PUT  /api/elm/employees/{id}/personal | /employment | /access | /salary | /onboarding
 *   GET  /api/elm/employees/{id}/account                                 full bank account number (restricted, audited)
 *   POST /api/elm/employees/{id}/documents                               multipart: file, docType, note (restricted)
 *   GET  /api/elm/documents/{docId}/download                             (restricted, audited)
 *   POST /api/elm/documents/{docId}/verify | /remove
 *   POST /api/elm/employees/{id}/assets                                  add or change an asset {id?, ...}
 *   POST /api/elm/employees/{id}/onboarding/complete                     the employee becomes ACTIVE
 *   POST /api/elm/employees/{id}/assign                                  {projectId, projectRole, supportLevel} (Super Admin)
 *   POST /api/elm/employees/{id}/exit                                    initiate offboarding
 *   PUT  /api/elm/exits/{exitId}                                         save offboarding
 *   POST /api/elm/exits/{exitId}/approve | /remove-access | /complete | /cancel
 */
@RestController
@RequestMapping("/api/elm")
public class ElmController {

    private final ElmService service;

    public ElmController(ElmService service) {
        this.service = service;
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String q, @RequestParam(required = false) String filter) {
        return service.list(q, filter);
    }

    @GetMapping("/options")
    public Map<String, Object> options() {
        return service.options();
    }

    @PostMapping("/employees")
    public Map<String, Object> create(@RequestBody ElmService.NewEmployee form) {
        return service.create(form);
    }

    @GetMapping("/employees/{id}")
    public Map<String, Object> person(@PathVariable long id) {
        return service.person(id);
    }

    @PutMapping("/employees/{id}/personal")
    public Map<String, Object> personal(@PathVariable long id, @RequestBody ElmService.Personal form) {
        return service.savePersonal(id, form);
    }

    @PutMapping("/employees/{id}/employment")
    public Map<String, Object> employment(@PathVariable long id, @RequestBody ElmService.Employment form) {
        return service.saveEmployment(id, form);
    }

    @PutMapping("/employees/{id}/access")
    public Map<String, Object> access(@PathVariable long id, @RequestBody ElmService.WorkAccess form) {
        return service.saveAccess(id, form);
    }

    @PutMapping("/employees/{id}/salary")
    public Map<String, Object> salary(@PathVariable long id, @RequestBody ElmService.Salary form) {
        return service.saveSalary(id, form);
    }

    @GetMapping("/employees/{id}/account")
    public ResponseEntity<Map<String, Object>> account(@PathVariable long id) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(service.revealAccount(id));
    }

    @PutMapping("/employees/{id}/onboarding")
    public Map<String, Object> onboarding(@PathVariable long id, @RequestBody ElmService.Checklist form) {
        return service.saveOnboarding(id, form);
    }

    @PostMapping("/employees/{id}/onboarding/complete")
    public Map<String, Object> completeOnboarding(@PathVariable long id) {
        return service.completeOnboarding(id);
    }

    @PostMapping("/employees/{id}/assign")
    public Map<String, Object> assign(@PathVariable long id, @RequestBody ElmService.Assign form) {
        return service.assign(id, form);
    }

    @PostMapping("/employees/{id}/documents")
    public Map<String, Object> upload(@PathVariable long id, @RequestParam("file") MultipartFile file, @RequestParam("docType") String docType,
                                      @RequestParam(required = false) String note) {
        return service.upload(id, docType, note, file);
    }

    @GetMapping("/documents/{docId}/download")
    public ResponseEntity<byte[]> download(@PathVariable long docId) {
        ElmService.Doc d = service.download(docId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.name(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(d.contentType()))
                .body(d.data());
    }

    @PostMapping("/documents/{docId}/verify")
    public Map<String, Object> verify(@PathVariable long docId) {
        return service.documentAction(docId, "verify");
    }

    @PostMapping("/documents/{docId}/remove")
    public Map<String, Object> remove(@PathVariable long docId) {
        return service.documentAction(docId, "remove");
    }

    @PostMapping("/employees/{id}/assets")
    public Map<String, Object> asset(@PathVariable long id, @RequestBody ElmService.Asset form) {
        return service.saveAsset(id, form);
    }

    @PostMapping("/employees/{id}/exit")
    public Map<String, Object> startExit(@PathVariable long id, @RequestBody ElmService.StartExit form) {
        return service.startExit(id, form);
    }

    @PutMapping("/exits/{exitId}")
    public Map<String, Object> saveExit(@PathVariable long exitId, @RequestBody ElmService.ExitForm form) {
        return service.saveExit(exitId, form);
    }

    @PostMapping("/exits/{exitId}/approve")
    public Map<String, Object> approve(@PathVariable long exitId) {
        return service.approveExit(exitId);
    }

    @PostMapping("/exits/{exitId}/remove-access")
    public Map<String, Object> removeAccess(@PathVariable long exitId) {
        return service.removeAccessNow(exitId);
    }

    @PostMapping("/exits/{exitId}/complete")
    public Map<String, Object> complete(@PathVariable long exitId) {
        return service.completeExit(exitId);
    }

    @PostMapping("/exits/{exitId}/cancel")
    public Map<String, Object> cancel(@PathVariable long exitId) {
        return service.cancelExit(exitId);
    }
}
