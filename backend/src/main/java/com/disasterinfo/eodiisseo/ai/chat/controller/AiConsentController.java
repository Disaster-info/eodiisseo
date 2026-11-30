package com.disasterinfo.eodiisseo.ai.chat.controller;

import com.disasterinfo.eodiisseo.ai.chat.adapter.ExternalAiConsentService;
import com.disasterinfo.eodiisseo.ai.chat.adapter.ExternalAiConsentService.Status;
import com.disasterinfo.eodiisseo.ai.chat.ChatException;
import com.disasterinfo.eodiisseo.auth.security.MemberPrincipal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("!test")
@ConditionalOnProperty(name = "eodiisseo.owned-http.enabled", havingValue = "true")
@RequestMapping("/api/v1/members/me/ai-consent")
public class AiConsentController {
    private final ExternalAiConsentService consent;

    public AiConsentController(ExternalAiConsentService consent) {
        this.consent = consent;
    }

    @GetMapping
    public Status status(@AuthenticationPrincipal MemberPrincipal principal) {
        requirePrincipal(principal);
        return consent.status(principal.memberId(), principal.sessionId());
    }

    @PatchMapping
    public Status update(@AuthenticationPrincipal MemberPrincipal principal, @RequestBody JsonNode request) {
        requirePrincipal(principal);
        if (request == null || !request.isObject() || request.size() != 1 || !request.path("consented").isBoolean()) {
            throw new ChatException(ChatException.Reason.INVALID_QUESTION, "consented must be a JSON boolean.");
        }
        return consent.update(principal.memberId(), principal.sessionId(), request.path("consented").asBoolean());
    }

    private static void requirePrincipal(MemberPrincipal principal) {
        if (principal == null || principal.memberId() == null || principal.sessionId() == null) {
            throw new ChatException(ChatException.Reason.UNAUTHENTICATED, "An active service session is required.");
        }
    }
}
