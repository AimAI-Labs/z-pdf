package io.github.aimailabs.zpdf.signing;

import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

import io.github.aimailabs.zpdf.api.ApiRequest;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/documents/{documentId}/sign-requests")
class SigningController {
    private final SigningService service;

    SigningController(SigningService service) {
        this.service = service;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SigningService.View> submit(@PathVariable UUID documentId, Principal principal,
            @RequestHeader("Idempotency-Key") String key, @RequestBody SigningService.Create input,
            HttpServletRequest request) throws IOException {
        var created = service.create(documentId, principal.getName(), key, input, ApiRequest.traceId(request));
        return ResponseEntity.status(created.replay() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/documents/" + documentId + "/sign-requests/" + created.view().requestId()))
                .body(created.view());
    }

    @GetMapping
    List<SigningService.View> list(@PathVariable UUID documentId, Principal principal) {
        return service.recent(documentId, principal.getName());
    }

    @GetMapping("/{requestId}")
    SigningService.View get(@PathVariable UUID documentId, @PathVariable UUID requestId, Principal principal) {
        return service.get(documentId, requestId, principal.getName());
    }

    @PostMapping(value = "/{requestId}/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    SigningService.View review(@PathVariable UUID documentId, @PathVariable UUID requestId, Principal principal,
            @RequestBody SigningService.Review input, HttpServletRequest request) {
        return service.review(documentId, requestId, principal.getName(), input, ApiRequest.traceId(request));
    }
}
