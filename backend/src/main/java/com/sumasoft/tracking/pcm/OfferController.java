package com.sumasoft.tracking.pcm;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Step 48: PCM salary structures and offers (Super Admin only).
 *   GET  /api/pcm/ctc-templates              POST /api/pcm/ctc-templates {id?, name, rules, isDefault}
 *   POST /api/pcm/ctc-templates/{id}/archive
 *   GET  /api/pcm/offers                     POST /api/pcm/offers {id?, candidateName, ..., breakdown}
 */
@RestController
@RequestMapping("/api/pcm")
public class OfferController {

    private final OfferService service;

    public OfferController(OfferService service) {
        this.service = service;
    }

    @GetMapping("/ctc-templates")
    public List<Map<String, Object>> templates() {
        return service.templates();
    }

    @PostMapping("/ctc-templates")
    public List<Map<String, Object>> saveTemplate(@RequestBody OfferService.TemplateForm form) {
        return service.saveTemplate(form);
    }

    @PostMapping("/ctc-templates/{id}/archive")
    public List<Map<String, Object>> archive(@PathVariable long id) {
        return service.archiveTemplate(id);
    }

    @GetMapping("/offers")
    public List<Map<String, Object>> offers() {
        return service.offers();
    }

    @PostMapping("/offers")
    public List<Map<String, Object>> saveOffer(@RequestBody OfferService.OfferForm form) {
        return service.saveOffer(form);
    }

}
