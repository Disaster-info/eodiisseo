package com.disasterinfo.eodiisseo.collection.controller;

import com.disasterinfo.eodiisseo.collection.service.DisasterMessageReader;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

@RestController @Profile("!test")
@RequestMapping("/api/v1/disasters/disaster-messages")
public class DisasterMessageController {
    private final DisasterMessageReader messages;

    public DisasterMessageController(DisasterMessageReader messages) { this.messages = messages; }

    @GetMapping
    public Map<String,Object> list(@RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size,
            @RequestParam(required=false) LocalDate fromDay, @RequestParam(required=false) LocalDate toDay,
            @RequestParam(required=false) String disasterType, @RequestParam(required=false) String recipientRegionId) {
        return messages.list(page, size, fromDay, toDay, disasterType, recipientRegionId);
    }

    @GetMapping("/{messageId}")
    public Map<String,Object> detail(@PathVariable UUID messageId) { return messages.detail(messageId); }
}
