package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import java.util.*;

/** Current administrative names are review evidence only. Provider IDs are never used as area codes. */
final class MessageRecipientAreas {
    private final Map<String,List<String>> byPath = new HashMap<>();

    MessageRecipientAreas(OwnedDatabase db) {
        for (var row : db.rows("""
                with recursive hierarchy as (
                  select area_code, name::text as full_name, 1 as depth, boundary_source_url
                  from admin_area where active and parent_area_code is null
                  union all
                  select child.area_code, parent.full_name||' '||child.name, parent.depth+1, child.boundary_source_url
                  from admin_area child join hierarchy parent on child.parent_area_code=parent.area_code
                  where child.active and parent.depth<8
                )
                select area_code, full_name from hierarchy where nullif(trim(boundary_source_url),'') is not null
                """)) {
            byPath.computeIfAbsent((String)row.get("full_name"), ignored->new ArrayList<>())
                    .add((String)row.get("area_code"));
        }
    }

    Map<String,Object> inspect(String recipientNames) {
        if ("전국".equals(recipientNames)) return Map.of("status","NATIONWIDE_LABEL","routingVerified",false);
        if (recipientNames == null || recipientNames.isBlank()) return unknown();
        var matches = new LinkedHashSet<String>();
        for (String entry : recipientNames.split("[,;]",-1)) {
            var keys = byPath.get(entry.strip().replaceAll("\\s+", " "));
            if (keys == null || keys.size() != 1) return unknown();
            matches.add(keys.getFirst());
        }
        return Map.of("status","CURRENT_HIERARCHY_MATCH","candidateAreaCodes",List.copyOf(matches),
                "basis","OFFICIAL_RECIPIENT_NAME_AND_CURRENT_ADMIN_HIERARCHY","routingVerified",false);
    }

    private static Map<String,Object> unknown() { return Map.of("status","UNVERIFIED","routingVerified",false); }
}
