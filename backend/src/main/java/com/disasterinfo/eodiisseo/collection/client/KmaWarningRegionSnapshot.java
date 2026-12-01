package com.disasterinfo.eodiisseo.collection.client;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.collection.domain.CollectedRecord;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.regex.Pattern;

final class KmaWarningRegionSnapshot {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuuMMddHHmm")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern ROW = Pattern.compile(
            "^([LS][A-Z0-9]{7})\\s+([0-9]{12})\\s+([0-9]{12})\\s+(\\S+)\\s+(\\S+)\\s+(.+)$");

    static CollectedRecord decode(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > 1_000_000) throw invalid();
        Charset encoding = StandardCharsets.UTF_8;
        String text;
        try { text = read(raw, encoding); }
        catch (CharacterCodingException utf8) {
            encoding = Charset.forName("EUC-KR");
            try { text = read(raw, encoding); } catch (CharacterCodingException e) { throw invalid(); }
        }
        if (!text.lines().anyMatch(line -> line.startsWith("#") && line.contains("REG_ID") && line.contains("REG_NAME")))
            throw invalid();
        var entries = new ArrayList<Map<String,String>>();
        var identities = new HashSet<String>();
        for (String line : text.lines().toList()) {
            line=line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            var match = ROW.matcher(line);
            if (!match.matches()) throw invalid();
            String code=match.group(1), start=match.group(2), end=match.group(3);
            try {
                if (!LocalDateTime.parse(start,TIME).isBefore(LocalDateTime.parse(end,TIME))) throw invalid();
            } catch (java.time.format.DateTimeParseException malformed) { throw invalid(); }
            if (!identities.add(code+":"+start)) throw invalid();
            var names=match.group(6).split(" {2,}",2);
            if (names.length!=2 || names[0].isBlank() || names[1].isBlank()) throw invalid();
            entries.add(Map.of("regionCode",code,"startKst",start,"endKst",end,
                    "characteristic",match.group(4),"parentCode",match.group(5),
                    "shortName",names[0].strip(),"name",names[1].strip(),"domain",code.startsWith("L")?"LAND":"SEA"));
        }
        if (entries.isEmpty()) throw invalid();
        return new CollectedRecord("wrn_reg-current",Map.of("rows",entries,"encoding",encoding.name(),
                "originalBase64",Base64.getEncoder().encodeToString(raw),"administrativeMapping","UNVERIFIED"));
    }

    private static String read(byte[] raw, Charset encoding) throws CharacterCodingException {
        return encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString();
    }

    private static ApiProblem invalid() {
        return new ApiProblem(502,"COLLECTION_INVALID_RESPONSE","Invalid KMA warning-region response.");
    }
}
