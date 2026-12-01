package com.disasterinfo.eodiisseo.weather.service;
import java.util.concurrent.locks.ReentrantLock;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.weather.client.WeatherProvider;
import com.disasterinfo.eodiisseo.weather.dto.WeatherObservation;
import com.disasterinfo.eodiisseo.weather.util.KmaGrid;

import com.disasterinfo.eodiisseo.weather.repository.WeatherRepository;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;

import static com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase.*;
import tools.jackson.databind.ObjectMapper;

@Service @Profile("!test")
public class WeatherService {
    private final WeatherRepository repository;private final WeatherProvider provider;private final Clock clock;private final ObjectMapper json;
    private final long cacheSeconds,staleSeconds,fallbackSeconds;private final String sourceKey;
    public WeatherService(WeatherRepository repository,WeatherProvider provider,Clock clock,ObjectMapper json,
        @Value("${WEATHER_CACHE_TTL_SECONDS:600}") long cache,@Value("${WEATHER_STALE_AFTER_SECONDS:7200}") long stale,
        @Value("${WEATHER_FALLBACK_MAX_AGE_SECONDS:10800}") long fallback,@Value("${WEATHER_SOURCE_ENDPOINT_KEY:WEATHER_API}") String sourceKey) {
        this.repository=repository;this.provider=provider;this.clock=clock;this.json=json;cacheSeconds=cache;staleSeconds=stale;fallbackSeconds=fallback;this.sourceKey=sourceKey;
        if(cache<=0 || stale<=cache || fallback<=stale) throw new IllegalStateException("Invalid weather cache/age settings");
    }
    private final java.util.concurrent.ConcurrentHashMap<String,ReentrantLock> gridLocks=new java.util.concurrent.ConcurrentHashMap<>(); // 격자 수(최대 약 3.7만)로 상한
    public Map<String,Object> currentCoordinates(double latitude,double longitude) {
        // Domain adapter only: caller authenticates before use. Coordinates are never stored as member locations.
        return current(null,latitude,longitude,null);
    }
    public Map<String,Object> current(UUID member,Double latitude,Double longitude,UUID interestArea) {
        validateInput(latitude,longitude,interestArea);
        String name=null;
        if(interestArea!=null) {
            if(!repository.tableExists("interest_area") || !repository.tableExists("admin_area")) throw new ApiProblem(503,"AREA_DEPENDENCY_NOT_READY","관심지역 스키마 연결이 필요합니다.");
            var area=repository.findInterestArea(interestArea);
            if(area==null) throw ApiProblem.missing("INTEREST_AREA_NOT_FOUND");if(!member.equals(area.get("member_id"))) throw ApiProblem.forbidden();
            if(area.get("latitude")==null || area.get("longitude")==null) throw ApiProblem.missing("AREA_LOCATION_NOT_FOUND");
            latitude=((Number)area.get("latitude")).doubleValue();longitude=((Number)area.get("longitude")).doubleValue();name=(String)area.get("display_name");
        }
        var grid=KmaGrid.from(latitude,longitude);
        if(grid.x()<1 || grid.x()>149 || grid.y()<1 || grid.y()>253) throw ApiProblem.missing("WEATHER_REGION_UNSUPPORTED");
        if(!repository.tableExists("data_source")) throw new ApiProblem(503,"WEATHER_SOURCE_NOT_READY","기상청 제공처 등록이 필요합니다.");
        var source=repository.findActiveWeatherSource(sourceKey);
        if(source==null) throw new ApiProblem(503,"WEATHER_SOURCE_NOT_READY","기상청 제공처 등록이 필요합니다.");
        var id=(UUID)source.get("source_id");
        var now=clock.instant();var previous=latest(id,grid);WeatherObservation observation=previous;
        boolean failed=false;
        // 기상청 호출 중에는 DB 트랜잭션·연결을 쥐지 않는다. 같은 격자의 동시 요청은 이 서버 안의 잠금에서만 기다리고
        // 잠금을 얻은 뒤 캐시를 다시 확인해 기상청은 한 번만 부른다.
        // ponytail: 서버 인스턴스별 잠금 — 여러 대로 늘리면 같은 격자를 인스턴스 수만큼 중복 호출할 수 있음 (필요 시 DB 갱신 담당 표시로 확장)
        var lock=fresh(previous,now)?null:gridLocks.computeIfAbsent(id+":"+grid.x()+":"+grid.y(),k->new ReentrantLock());
        if(lock!=null && !awaitRefresh(lock)) {
            observation=latest(id,grid);
            Instant checkedAt=clock.instant();
            if(observation==null || !observation.observedAt().plusSeconds(fallbackSeconds).isAfter(checkedAt)) {
                throw new ApiProblem(503,"WEATHER_REFRESH_IN_PROGRESS","기상정보 갱신 중입니다.");
            }
            failed=!fresh(observation,checkedAt);
        } else if(lock!=null) { try { previous=latest(id,grid);observation=previous;
        if(!fresh(previous,now)) {
            try {
                observation=provider.current(grid,now);
                if(observation.observedAt().isAfter(now) || !observation.observedAt().plusSeconds(fallbackSeconds).isAfter(now)) throw new ApiProblem(502,"WEATHER_DATA_UNAVAILABLE","유효한 실황 자료가 없습니다.");
                repository.saveObservation(
                    UUID.randomUUID(),id,observation.temperature(),observation.code(),observation.observedAt(),observation.collectedAt(),grid.x(),grid.y(),observation.basis(),observation.skyValidAt(),json.writeValueAsString(observation.sourcePayload()));
            } catch(ApiProblem failure) {
                if(previous==null || !previous.observedAt().plusSeconds(fallbackSeconds).isAfter(now)) throw failure;
                observation=previous;failed=true;
            }
        } } finally { lock.unlock(); } }
        return object("location",object("name",name,"latitude",latitude,"longitude",longitude),"temperature",observation.temperature(),
            "weatherCode",observation.code(),"weatherText",weatherText(observation.code()),"observedAt",observation.observedAt(),"collectedAt",observation.collectedAt(),
            "conditionBasis",observation.basis(),"skyValidAt",observation.skyValidAt(),"skyIssuedAt",observation.sourcePayload().get("skyIssuedAt"),
            "stale",failed||!observation.observedAt().plusSeconds(staleSeconds).isAfter(now),"guidance",guidance(observation.code()));
    }
    private boolean awaitRefresh(ReentrantLock lock) {
        try {
            return lock.tryLock(2,java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ApiProblem(503,"WEATHER_REFRESH_INTERRUPTED","기상정보 요청이 중단되었습니다.");
        }
    }
    private boolean fresh(WeatherObservation previous,Instant now) {
        return previous!=null && previous.collectedAt().plusSeconds(cacheSeconds).isAfter(now) && previous.observedAt().plusSeconds(staleSeconds).isAfter(now)
            && (!"UNKNOWN".equals(previous.code()) || "2".equals(previous.sourcePayload().get("skySelectionVersion")))
            && (!"FORECAST".equals(previous.basis()) || previous.skyValidAt()!=null && previous.skyValidAt().plusSeconds(3600).isAfter(now));
    }
    private WeatherObservation latest(UUID source,KmaGrid grid) {
        var row=repository.findLatestObservation(source,grid.x(),grid.y());
        if (row==null) return null;
        var metadata=new HashMap<String,String>();
        if (row.get("sky_selection_version") instanceof String version) metadata.put("skySelectionVersion",version);
        if (row.get("sky_issued_at") instanceof String issued) metadata.put("skyIssuedAt",issued);
        return new WeatherObservation((BigDecimal)row.get("temperature_c"),(String)row.get("condition_code"),(String)row.get("condition_basis"),
                instant(row.get("observed_at")),instant(row.get("collected_at")),instant(row.get("sky_valid_at")),Map.copyOf(metadata));
    }
    public static void validateInput(Double latitude,Double longitude,UUID interestArea) {
        boolean coordinate=latitude!=null || longitude!=null;
        if(coordinate==(interestArea!=null) || coordinate && (latitude==null || longitude==null)) throw ApiProblem.bad("좌표 한 쌍 또는 관심지역 중 하나가 필요합니다.");
        if(coordinate) KmaGrid.from(latitude,longitude);
    }
    private String weatherText(String code) { return switch(code) {case "SUNNY"->"맑음";case "CLOUDY"->"구름 많음";case "OVERCAST"->"흐림";case "RAIN"->"비";case "SNOW"->"눈";case "SLEET"->"비 또는 눈";default->"상태 미확인";}; }
    private String guidance(String code) { return switch(code) {case "RAIN","SLEET"->"외출 시 우산을 준비하세요.";case "SNOW"->"미끄러운 길에 주의하세요.";case "UNKNOWN"->"최신 기상청 안내를 확인하세요.";default->"공식 기상정보와 현장 상황을 함께 확인하세요.";}; }
}
