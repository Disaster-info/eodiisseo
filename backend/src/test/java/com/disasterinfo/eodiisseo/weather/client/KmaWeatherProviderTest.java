package com.disasterinfo.eodiisseo.weather.client;
import com.disasterinfo.eodiisseo.weather.util.KmaGrid;
import com.sun.net.httpserver.HttpServer;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase.object;

class KmaWeatherProviderTest {
    private HttpServer server;
    private final ObjectMapper json=new ObjectMapper();
    private final AtomicBoolean encodedOnce=new AtomicBoolean();
    private boolean observationError,forecastError,missingTemperature;
    private java.util.function.Function<String,List<Map<String,Object>>> forecasts;
    private final List<String> issues=new java.util.concurrent.CopyOnWriteArrayList<>();
    private String pty="0";
    private String forecastResult="00";
    @BeforeEach void start() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange->{
            var params=new HashMap<String,String>();
            for(var pair:exchange.getRequestURI().getRawQuery().split("&")) { var parts=pair.split("=",2);params.put(parts[0],URLDecoder.decode(parts[1],StandardCharsets.UTF_8)); }
            encodedOnce.set("test+/key=".equals(params.get("serviceKey")));
            boolean forecast=exchange.getRequestURI().getPath().endsWith("getUltraSrtFcst");
            String issue=params.get("base_date")+params.get("base_time");
            if(forecast) issues.add(issue);
            var items=new ArrayList<Map<String,Object>>();
            for(var category:forecast?List.of("SKY"):List.of("T1H","PTY")) {
                if(missingTemperature && category.equals("T1H")) continue;
                var row=object("baseDate",params.get("base_date"),"baseTime",params.get("base_time"),"nx",60,"ny",127,"category",category);
                if(forecast) {row.put("fcstDate","20261016");row.put("fcstTime","1200");row.put("fcstValue","3");}
                else row.put("obsrValue",category.equals("T1H")?"22.4":pty);items.add(row);
            }
            if(forecast&&forecasts!=null) {
                items.clear();
                items.addAll(forecasts.apply(issue));
            }
            var response=object("response",object("header",object("resultCode",observationError?"30":forecast?forecastResult:"00"),"body",object("totalCount",items.size(),"items",object("item",items))));
            byte[] body=json.writeValueAsBytes(response);exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(forecast&&forecastError?500:200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });server.start();
    }
    @AfterEach void stop() { server.stop(0); }
    private KmaWeatherProvider provider() { return new KmaWeatherProvider("test%2B%2Fkey%3D","http://127.0.0.1:"+server.getAddress().getPort()); }
    @Test void usesKoreanForecastDateAndKeepsObservationAndSkyTimesSeparate() {
        var now=Instant.parse("2026-10-16T03:00:00Z");var weather=provider().current(new KmaGrid(60,127),now);
        assertEquals("CLOUDY",weather.code());assertEquals("FORECAST",weather.basis());
        assertEquals(Instant.parse("2026-10-16T02:00:00Z"),weather.observedAt());assertEquals(now,weather.skyValidAt());assertTrue(encodedOnce.get());
    }
    @Test void httpSuccessWithProviderErrorIsNotSuccessfulWeather() {
        observationError=true;assertEquals(502,assertThrows(ApiProblem.class,()->provider().current(new KmaGrid(60,127),Instant.parse("2026-10-16T03:00:00Z"))).status());
    }
    @Test void missingTemperatureIsNotCachedAsSuccessfulWeather() {
        missingTemperature=true;
        assertEquals(502,assertThrows(ApiProblem.class,()->provider().current(new KmaGrid(60,127),Instant.parse("2026-10-16T03:00:00Z"))).status());
    }
    @Test void optionalForecastFailurePreservesObservationAndDoesNotInventSunny() {
        forecastError=true;var weather=provider().current(new KmaGrid(60,127),Instant.parse("2026-10-16T03:00:00Z"));
        assertEquals("UNKNOWN",weather.code());assertEquals("22.4",weather.temperature().toPlainString());assertNull(weather.skyValidAt());
    }
    private Map<String,Object> sky(String issue,String valid,int gridX,String value) {
        return object("baseDate",issue.substring(0,8),"baseTime",issue.substring(8,10)+"00",
                "nx",gridX,"ny",127,"category","SKY","fcstDate",valid.substring(0,8),"fcstTime",valid.substring(8),"fcstValue",value);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "01T09:00,202612010830,202612010900", "01T09:15,202612010830,202612010900",
        "01T09:30,202612010830,202612010900", "01T09:44,202612010830,202612010900",
        "01T09:45,202612010830,202612010900", "01T09:51,202612010830,202612010900",
        "01T09:59,202612010830,202612010900", "01T10:00,202612010930,202612011000",
        "01T23:59,202612012230,202612012300", "02T00:00,202612012330,202612020000",
        "02T00:10,202612012330,202612020000"
    })
    void requestsLatestPublishedIssueThatCanContainTarget(String local,String expectedIssue,String valid) {
        forecasts=issue->List.of(sky(issue,"202612011100",60,"3"),sky(issue,valid,60,"1"));
        Instant now=LocalDateTime.parse("2026-12-"+local).atZone(ZoneId.of("Asia/Seoul")).toInstant();
        var result=provider().current(new KmaGrid(60,127),now);
        assertEquals(List.of(expectedIssue),issues);
        assertEquals("SUNNY",result.code());
        assertEquals(now.truncatedTo(java.time.temporal.ChronoUnit.HOURS),result.skyValidAt());
        assertEquals(result.skyValidAt().minusSeconds(1800).toString(),result.sourcePayload().get("skyIssuedAt"));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"empty","missing","wrongGrid","wrongTime"})
    void usesOlderIssueWhenFirstIssueHasNoUsableSky(String scenario) {
        forecasts=issue->issue.endsWith("0730")?List.of(sky(issue,"202612010900",60,"4")):switch(scenario){
            case "empty" -> List.of();
            case "missing" -> List.of(object("baseDate","20261201","baseTime","0800","nx",60,"ny",127,"category","T1H"));
            case "wrongGrid" -> List.of(sky(issue,"202612010900",61,"1"));
            default -> List.of(sky(issue,"202612010800",60,"1"));
        };
        var result=provider().current(new KmaGrid(60,127),Instant.parse("2026-12-01T00:51:00Z"));
        assertEquals(List.of("202612010830","202612010730"),issues);
        assertEquals("OVERCAST",result.code());
    }
    @Test void stopsForecastRetriesAtProviderQuotaAndKeepsPrecipitationCode() {
        forecastResult="22";
        pty="1";
        var result=provider().current(new KmaGrid(60,127),Instant.parse("2026-12-01T00:51:00Z"));
        assertEquals(List.of("202612010830"),issues);
        assertEquals("RAIN",result.code());
        assertEquals("OBSERVATION",result.basis());
        assertNull(result.skyValidAt());
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="EOD_WEATHER_LIVE_KEY",matches=".+")
    void realProviderReproducesTheOperationalGridWithValidSky() {
        var real=new KmaWeatherProvider(System.getenv("EOD_WEATHER_LIVE_KEY"),
                "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0");
        var result=real.current(new KmaGrid(61,131),Instant.parse("2026-12-01T00:51:00Z"));
        assertEquals("SUNNY",result.code());
        assertEquals("2026-11-30T23:30:00Z",result.sourcePayload().get("skyIssuedAt"));
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"),result.skyValidAt());
    }
}
