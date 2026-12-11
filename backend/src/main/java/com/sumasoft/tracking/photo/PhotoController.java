package com.sumasoft.tracking.photo;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Step 50: profile photos.
 *   GET    /api/photos/{userId}        {dataUrl} (or no dataUrl when there is no photo)
 *   PUT    /api/photos/me              {dataUrl}  my own photo
 *   DELETE /api/photos/me
 *   PUT    /api/photos/{userId}        {dataUrl}  HR / Super Admin for an employee
 *   DELETE /api/photos/{userId}
 */
@RestController
@RequestMapping("/api/photos")
public class PhotoController {

    private final PhotoService service;

    public PhotoController(PhotoService service) {
        this.service = service;
    }

    @GetMapping("/{userId:\\d+}")
    public ResponseEntity<Map<String, Object>> get(@PathVariable long userId) {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS).cachePrivate()).body(service.get(userId));
    }

    @PutMapping("/me")
    public Map<String, Object> saveMine(@RequestBody PhotoService.PhotoForm form) {
        return service.save(null, form);
    }

    @DeleteMapping("/me")
    public Map<String, Object> removeMine() {
        return service.remove(null);
    }

    @PutMapping("/{userId:\\d+}")
    public Map<String, Object> save(@PathVariable long userId, @RequestBody PhotoService.PhotoForm form) {
        return service.save(userId, form);
    }

    @DeleteMapping("/{userId:\\d+}")
    public Map<String, Object> remove(@PathVariable long userId) {
        return service.remove(userId);
    }
}
