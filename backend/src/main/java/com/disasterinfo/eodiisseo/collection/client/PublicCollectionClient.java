package com.disasterinfo.eodiisseo.collection.client;

import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import com.disasterinfo.eodiisseo.collection.domain.CollectedRecord;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.*;

/** Only documented, paginated JSON contracts. No provider URLs or bodies enter failure logs. */
@Component @Profile("!test")
public class PublicCollectionClient implements CollectionClient {
    static final String FOREST = "FOREST_WILDFIRE_RISK";
    public static final String KMA_HUB_REGION = "KMA_HUB_REGION";
    private static final String KMA_HUB_REGION_URL = "https://apihub.kma.go.kr/api/typ01/url/wrn_reg.php";
    private static final String FOREST_BASE = "https://apis.data.go.kr/1400377/forestPointV2";
    private static final java.time.format.DateTimeFormatter FOREST_DATE =
            java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH").withResolverStyle(java.time.format.ResolverStyle.STRICT);
    private record Endpoint(String url,String key,boolean safety) {}
    private final Map<String,Endpoint> endpoints;private final RestClient http;private final ObjectMapper json;private final Clock clock;
    private final CollectionCallBudget budget;
    private final Environment env;
    @org.springframework.beans.factory.annotation.Autowired
    public PublicCollectionClient(Environment env,ObjectMapper json,Clock clock,CollectionCallBudget budget){this(env,json,clock,defaultHttp(),budget);}
    public PublicCollectionClient(Environment env,ObjectMapper json,Clock clock){this(env,json,clock,defaultHttp(),null);}
    PublicCollectionClient(Environment env,ObjectMapper json,Clock clock,RestClient http){
        this(env,json,clock,http,null);
    }
    private PublicCollectionClient(Environment env,ObjectMapper json,Clock clock,RestClient http,CollectionCallBudget budget){
        this.json=json;this.clock=clock;this.env=env;this.budget=budget;
        String kma=first(env,"KMA_PUBLIC_SERVICE_KEY","KMA_SERVICE_KEY","DATA_GO_KR_SERVICE_KEY");
        String forestUrl=env.getProperty("FOREST_BASE_URL",FOREST_BASE);
        endpoints=Map.of(
            "KMA_EARTHQUAKE",new Endpoint("https://apis.data.go.kr/1360000/EqkInfoService/getEqkMsg",kma,false),
            "KMA_WARNING",new Endpoint("https://apis.data.go.kr/1360000/WthrWrnInfoService/getWthrWrnList",kma,false),
            "SAFETYDATA_DISASTER_MESSAGE",new Endpoint("https://www.safetydata.go.kr/V2/api/DSSP-IF-00247",first(env,"SAFETYDATA_DISASTER_MESSAGE_KEY","SAFETY_DISASTER_MESSAGE_KEY"),true),
            "SAFETYDATA_EARTHQUAKE_SHELTER",new Endpoint("https://www.safetydata.go.kr/V2/api/DSSP-IF-10943",first(env,"SAFETYDATA_EARTHQUAKE_SHELTER_KEY","SAFETY_SERVICE_KEY"),true),
            "SAFETYDATA_EARTHQUAKE_HOUSING",new Endpoint("https://www.safetydata.go.kr/V2/api/DSSP-IF-20661",
                    first(env,"SAFETYDATA_EARTHQUAKE_HOUSING_KEY","SAFETY_EQ_TEMP_KEY"),true),
            "SAFETYDATA_VICTIM_HOUSING",new Endpoint("https://www.safetydata.go.kr/V2/api/DSSP-IF-10945",
                    first(env,"SAFETYDATA_VICTIM_HOUSING_KEY","SAFETY_TEMP_KEY"),true),
            "CIVIL_SHELTER",new Endpoint("https://apis.data.go.kr/1741000/civil_defense_shelter_info/info",
                    civilKey(env),false),
            KMA_HUB_REGION,new Endpoint(KMA_HUB_REGION_URL,
                    KMA_HUB_REGION_URL.equals(env.getProperty("KMA_HUB_REGION_URL",KMA_HUB_REGION_URL).replace("/typ01//url/", "/typ01/url/"))
                    ? first(env,"KMA_HUB_AUTH_KEY") : "",false),
            FOREST,new Endpoint(FOREST_BASE+"/forestPointListSigunguSearchV2",
                    FOREST_BASE.equals(forestUrl) || (FOREST_BASE+"/").equals(forestUrl) ? forestKey(env) : "",false));
        this.http=http;
    }
    private static RestClient defaultHttp(){var factory=new SimpleClientHttpRequestFactory();factory.setConnectTimeout(Duration.ofSeconds(3));factory.setReadTimeout(Duration.ofSeconds(10));return RestClient.builder().requestFactory(factory).build();}
    private static String first(Environment env,String... keys){for(var k:keys){String v=env.getProperty(k,"");if(!v.isBlank())return v;}return "";}
    private static String civilKey(Environment env) {
        String base="https://apis.data.go.kr/1741000/civil_defense_shelter_info";
        String configured=env.getProperty("CIVIL_SHELTER_BASE_URL",base).replaceFirst("/$","");
        return Set.of(base,base+"/info").contains(configured) ? first(env,"CIVIL_SHELTER_SERVICE_KEY") : "";
    }
    public static boolean shelterSource(String key) {
        return Set.of("SAFETYDATA_EARTHQUAKE_SHELTER","SAFETYDATA_EARTHQUAKE_HOUSING",
                "SAFETYDATA_VICTIM_HOUSING","CIVIL_SHELTER").contains(key);
    }
    private static String forestKey(Environment env) {
        String key=first(env,"FOREST_SERVICE_KEY");
        try { return key.contains("%") ? java.net.URLDecoder.decode(key,java.nio.charset.StandardCharsets.UTF_8) : key; }
        catch (IllegalArgumentException malformed) { return ""; }
    }
    public Set<String> configuredSources(){
        var result=new HashSet<String>();
        endpoints.forEach((key,endpoint)->{
            boolean defaultEnabled=!shelterSource(key) && !Set.of(FOREST,KMA_HUB_REGION).contains(key);
            if(!endpoint.key().isBlank() && env.getProperty("COLLECTION_"+key+"_ENABLED",Boolean.class,defaultEnabled)
                    && (!shelterSource(key) || shelterBudgetConfigured(key,endpoint))
                    && (!FOREST.equals(key) || !forestRegions().isEmpty()
                        && env.getProperty("COLLECTION_FOREST_WILDFIRE_RISK_DAILY_LIMIT",Integer.class,0)>0)) result.add(key);
        });
        return Set.copyOf(result);
    }
    private boolean shelterBudgetConfigured(String source, Endpoint endpoint) {
        if (env.getProperty("COLLECTION_"+source+"_DAILY_LIMIT",Integer.class,0) <= 0) return false;
        if (!"SAFETYDATA".equals(quotaScope(source,endpoint))) return true;
        int reserve = env.getProperty("COLLECTION_SAFETYDATA_MESSAGE_RESERVE",Integer.class,0);
        return reserve > 0 && env.getProperty("COLLECTION_SAFETYDATA_DAILY_LIMIT",Integer.class,0) > reserve;
    }
    public List<String> forestRegions() {
        String configured=env.getProperty("COLLECTION_FOREST_REGION_CODES","").strip();
        if (configured.isEmpty()) return List.of();
        var regions=Arrays.stream(configured.split(",",-1)).map(String::strip).distinct().toList();
        return regions.size() <= 30 && regions.stream().allMatch(code->code.matches("[0-9]{5}")) ? regions : List.of();
    }
    public List<CollectedRecord> fetch(String source,Runnable heartbeat){
        var endpoint=endpoints.get(source);
        if(!configuredSources().contains(source))throw new ApiProblem(503,"COLLECTION_SOURCE_NOT_CONFIGURED","제공처 설정이 필요합니다.");
        if(KMA_HUB_REGION.equals(source)){
            heartbeat.run();
            if(budget!=null)budget.reserve(KMA_HUB_REGION,source);
            byte[] payload;
            try {
                payload=http.get().uri(endpoint.url()+"?tmfc=0&authKey={key}",endpoint.key()).retrieve().body(byte[].class);
            } catch(org.springframework.web.client.RestClientResponseException e){
                if(e.getStatusCode().value()==429)throw rateLimited();
                throw new ApiProblem(502,"COLLECTION_PROVIDER_REJECTED","KMA API Hub rejected the request.");
            } catch(RuntimeException e){
                throw new ApiProblem(502,"COLLECTION_PROVIDER_FAILED","KMA API Hub request failed.");
            }
            return List.of(KmaWarningRegionSnapshot.decode(payload));
        }
        LocalDate day=LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        if (FOREST.equals(source)) {
            var result=new ArrayList<CollectedRecord>();
            for (String region:forestRegions()) {
                var rows=fetchPages(source,endpoint,day,day,"&localAreas="+region+"&excludeForecast=0",false,heartbeat);
                if (rows.stream().anyMatch(row->!region.equals(Objects.toString(row.payload().get("sigucode"),""))))
                    throw invalid();
                result.addAll(rows);
            }
            return List.copyOf(result);
        }
        return fetchPages(source,endpoint,day.minusDays(1),day,"",false,heartbeat);
    }
    public boolean warningDetailsEnabled(){
        return env.getProperty("COLLECTION_KMA_WARNING_DETAILS_ENABLED",Boolean.class,false);
    }
    public Duration warningDetailRefresh(){
        long minutes=env.getProperty("COLLECTION_KMA_WARNING_DETAIL_REFRESH_MINUTES",Long.class,360L);
        if(minutes<60||minutes>1440)throw new IllegalArgumentException("Invalid KMA warning detail refresh interval");
        return Duration.ofMinutes(minutes);
    }
    public List<CollectedRecord> warningDetails(String operation,LocalDate from,LocalDate to,String station,Runnable heartbeat){
        return warningDetails(operation, from, to, station, false, heartbeat);
    }
    public List<CollectedRecord> warningDetails(String operation,LocalDate from,LocalDate to,String station,boolean priority,Runnable heartbeat){
        if(!Set.of("getWthrWrnMsg","getPwnCd").contains(operation) || !station.matches("[0-9]{1,5}"))
            throw new IllegalArgumentException("Unknown warning detail request");
        var list=endpoints.get("KMA_WARNING");
        var endpoint=new Endpoint(list.url().replace("getWthrWrnList",operation),list.key(),false);
        return fetchPages(operation,endpoint,from,to,"&stnId="+station,priority,heartbeat);
    }
    private List<CollectedRecord> fetchPages(String source,Endpoint endpoint,LocalDate from,LocalDate to,String extra,boolean priority,Runnable heartbeat){
        var records=new LinkedHashMap<String,CollectedRecord>();int received=0;Integer expected=null;
        String today=to.format(DateTimeFormatter.BASIC_ISO_DATE);
        String start=from.format(DateTimeFormatter.BASIC_ISO_DATE);
        boolean civil="CIVIL_SHELTER".equals(source);
        int pageSize=shelterSource(source)?env.getProperty("COLLECTION_"+source+"_PAGE_SIZE",Integer.class,100):100;
        if(pageSize<1||pageSize>(civil?100:1000))throw invalid();
        var quotaDay = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        for(int page=1;page<=1000;page++){
            if (shelterSource(source) && !quotaDay.equals(LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")))))
                throw new ApiProblem(503,"COLLECTION_DAILY_QUOTA_EXHAUSTED","Shelter snapshot crossed the daily budget window.");
            heartbeat.run();final int currentPage=page;String raw;
            if(budget!=null) {
                if(priority) budget.reservePriorityDetail(quotaScope(source,endpoint),source);
                else budget.reserve(quotaScope(source,endpoint),source);
            }
            try{
                raw=http.get().uri(endpoint.url() + (civil?"?serviceKey={key}&type=json":FOREST.equals(source)?"?ServiceKey={key}&_type=json":
                        endpoint.safety()?"?serviceKey={key}&returnType=json":"?serviceKey={key}&dataType=JSON")
                    +"&pageNo="+currentPage+"&numOfRows="+pageSize
                    +(source.equals("SAFETYDATA_DISASTER_MESSAGE")?"&crtDt="+start:!endpoint.safety()&&!FOREST.equals(source)&&!civil?"&fromTmFc="+start+"&toTmFc="+today:"")
                    +extra,endpoint.key()).retrieve().body(String.class);
            }catch(org.springframework.web.client.RestClientResponseException e){
                if(e.getStatusCode().value()==429)throw rateLimited();
                throw new ApiProblem(502,"COLLECTION_PROVIDER_FAILED","외부 API 조회에 실패했습니다.");
            }catch(RuntimeException e){throw new ApiProblem(502,"COLLECTION_PROVIDER_FAILED","외부 API 조회에 실패했습니다.");}
            JsonNode root;try{root=json.readTree(raw);}catch(RuntimeException e){throw invalid();}
            var envelope=endpoint.safety()?root:root.path("response");
            String code=envelope.path("header").path("resultCode").asText();
            // KMA explicitly represents no matching data with resultCode 03.
            if(!endpoint.safety()&&code.equals("03")){if(page==1)return List.of();throw invalid();}
            if(code.equals("22"))throw rateLimited();
            if(!(civil?"0".equals(code):"00".equals(code)))throw new ApiProblem(502,"COLLECTION_PROVIDER_REJECTED","제공처가 수집 요청을 거절했습니다.");
            var body=endpoint.safety()?envelope:envelope.path("body");
            JsonNode total=body.path("totalCount");
            if(!total.isIntegralNumber()&&!total.isTextual())throw invalid();
            int count;try{count=Integer.parseInt(total.asText());}catch(Exception e){throw invalid();}
            if(count<0)throw invalid();
            if (page == 1 && shelterSource(source) && count > 0) {
                long pages = (count + (long)pageSize - 1) / pageSize;
                if (pages > 1000) throw invalid();
                if (budget != null) budget.checkShelterSnapshot(quotaScope(source,endpoint),source,pages);
            }
            if(expected!=null&&expected!=count)throw new ApiProblem(502,"COLLECTION_SNAPSHOT_CHANGED","페이지 수집 중 제공처 자료 건수가 변경되었습니다.");expected=count;
            var items=endpoint.safety()?envelope.path("body"):body.path("items").path("item");
            if(civil && items.isMissingNode())items=body.path("items");
            boolean noticeList=Set.of("KMA_EARTHQUAKE","KMA_WARNING").contains(source);
            if(count==0){
                if(page!=1 || (items.isArray()&&!items.isEmpty()))throw invalid();
                return List.of();
            }
            if(!items.isArray()||items.isEmpty())throw invalid();
            // The code feed can contain multiple rows for the same station/sequence/area/action.
            // Preserve all rows and verify page metadata. Its row ordinal is never an announcement ID.
            boolean warningCodes=source.equals("getPwnCd");
            if(noticeList && ((body.has("pageNo")&&body.path("pageNo").asInt(-1)!=page)
                    || items.size()!=Math.min(pageSize,count-received)))throw invalid();
            if((warningCodes || FOREST.equals(source) || shelterSource(source))
                    && (body.path("pageNo").asInt(-1)!=page || body.path("numOfRows").asInt(-1)!=pageSize
                    || items.size()!=Math.min(pageSize,count-received)))throw invalid();
            int ordinal=0;
            for(var item:items){
                if(!item.isObject())throw invalid();
                @SuppressWarnings("unchecked") Map<String,Object> payload=json.convertValue(item,Map.class);
                String key=warningCodes?page+":"+(ordinal++):recordKey(source,payload);
                var record=new CollectedRecord(key,payload);
                var old=records.putIfAbsent(key,record);if(old!=null)throw new ApiProblem(502,"COLLECTION_DUPLICATE_RECORD","제공처 페이지에 같은 원본 키가 중복되었습니다.");
            }
            received+=items.size();if(received>=count){if(received!=count)throw invalid();return List.copyOf(records.values());}
        }
        throw new ApiProblem(502,"COLLECTION_INCOMPLETE","전체 페이지를 받지 못했습니다.");
    }
    private String quotaScope(String source,Endpoint endpoint){
        if("CIVIL_SHELTER".equals(source))return source;
        if(FOREST.equals(source))return FOREST;
        if(!endpoint.safety())return "KMA";
        return env.getProperty("COLLECTION_SAFETYDATA_SHARED_QUOTA",Boolean.class,false)
                || endpoints.entrySet().stream().anyMatch(other->!source.equals(other.getKey())
                    && other.getValue().safety() && endpoint.key().equals(other.getValue().key()))
                ? "SAFETYDATA" : source;
    }
    private String recordKey(String source,Map<String,Object> row){
        if(FOREST.equals(source)) {
            String region=required(row,"sigucode"), date=required(row,"analdate");
            if (!region.matches("[0-9]{5}") || !date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}")) throw invalid();
            try { LocalDateTime.parse(date, FOREST_DATE); } catch(DateTimeException e) { throw invalid(); }
            return region+":"+date;
        }
        if(source.equals("SAFETYDATA_DISASTER_MESSAGE"))return required(row,"SN");
        if("CIVIL_SHELTER".equals(source))return required(row,"MNG_NO");
        if(shelterSource(source))return required(row,"ARCD")+":"+required(row,"ACMDFCLTY_SN");
        // tmSeq resets monthly; retain year-month, issuing station and announcement identity.
        String time=required(row,"tmFc");if(time.length()<6)throw invalid();
        String key=time.substring(0,6)+":"+required(row,"stnId")+":"+required(row,"tmSeq");
        if(source.equals("KMA_EARTHQUAKE"))key+=":"+required(row,"fcTp");
        if(source.equals("getWthrWrnMsg"))key+=":"+time;
        return key;
    }
    private String required(Map<String,Object> row,String key){var v=row.get(key);if(v==null||v.toString().isBlank())throw invalid();return v.toString();}
    private ApiProblem invalid(){return new ApiProblem(502,"COLLECTION_INVALID_RESPONSE","제공처 응답 규격을 확인하세요.");}
    private ApiProblem rateLimited(){return new ApiProblem(502,"COLLECTION_PROVIDER_RATE_LIMITED","외부 API 호출 한도를 초과했습니다.");}
}
