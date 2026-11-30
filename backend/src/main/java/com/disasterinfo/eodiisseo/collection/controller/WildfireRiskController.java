package com.disasterinfo.eodiisseo.collection.controller;

import com.disasterinfo.eodiisseo.collection.service.WildfireRiskReader;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController @Profile("!test")
public class WildfireRiskController {
    private final WildfireRiskReader reader;

    public WildfireRiskController(WildfireRiskReader reader) { this.reader=reader; }

    @GetMapping("/api/v1/disasters/wildfire-risk")
    public Map<String,Object> latest(@RequestParam(required=false) String regionCode) {
        return reader.latest(regionCode);
    }
}
