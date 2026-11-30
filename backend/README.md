# eodiisseo Backend

Java 21 / Spring Boot 4.0.8 / Gradle 8.14.4 (Groovy DSL)

위치·관심지역·재난 수집의 실행·검증 방법은 [백엔드 담당 기능 개발 가이드](../docs/백엔드_담당_기능_개발_가이드.md)를 참고합니다.

## 빌드

저장소 루트에서 `cd backend` 후 실행합니다.

- Linux/macOS: `./gradlew build`
- Windows PowerShell: `.\gradlew.bat build`

테스트는 DB 자동 설정을 제외한 test 프로필로 애플리케이션 컨텍스트를 검증합니다.
PostgreSQL 접속과 PostGIS 공간 쿼리는 이 테스트의 검증 대상이 아닙니다.

## 실행 환경

`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 프로세스 환경 변수로 설정한 후
`./gradlew bootRun` (Windows: `.\gradlew.bat bootRun`)을 실행합니다.
외부 API를 쓰는 기능은 해당 키(`TMAP_APP_KEY`, `SAFETYDATA_EARTHQUAKE_SHELTER_KEY` 등)도 환경 변수 또는 루트 `.env`로 설정합니다.
루트 `.env.example`은 변수 목록이며 Spring Boot가 `.env`를 자동으로 읽지는 않습니다.
DB URL은 PostgreSQL JDBC URL로 설정하고, 대상 DB에는 PostGIS 확장이 준비되어 있어야 합니다.
PostgreSQL JDBC 드라이버와 Hibernate Spatial을 포함하며 테이블이나 확장을 자동 생성하지 않습니다.

## 처음 실행·기존 DB 업그레이드 체크

- **필수 값**: `JWT_SECRET`(32바이트 이상)이 없으면 시작하지 않습니다. 알림 암호화(`eodiisseo.notification.crypto.enabled=true`)를 켜면 `EODIISSEO_NOTIFICATION_TOKEN_KEY_PATH`의 키 파일(32바이트 Base64 한 줄, `openssl rand -base64 32`)도 필요합니다.
- **마이그레이션 폴더**: 운영은 `classpath:db/migration,classpath:db/owned-runtime`(RAG 벡터를 쓰면 `classpath:db/rag-vector` 추가)를 지정합니다. 폴더끼리 버전 번호가 섞여 있어 `application.yml`에서 `spring.flyway.out-of-order=true`를 켜 둡니다. 이 설정이 없으면 기본 폴더만 적용된 DB에 `owned-runtime`을 처음 켤 때 "Detected resolved migration not applied"로 시작이 멈춥니다.
- **기존 회원 알림 기본 설정**: 가입 시 자동 생성은 새 회원에게만 적용됩니다. 기존 DB를 업그레이드했다면 한 번 실행합니다. (`apply` 없이 실행하면 대상 수만 확인)
  ```bash
  psql "<접속 정보>" -v apply=true -f backend/scripts/database/initialize-notification-settings.sql
  ```
- **macOS·Linux**: `./gradlew`로 실행합니다. `backend/scripts/database/*.ps1` 운영 스크립트는 PowerShell(`pwsh`)이 필요합니다.

## 계층 구조

기능(도메인)별 패키지 안에 Controller → Service → Repository 계층을 두고, 계층 간 데이터는 DTO로 주고받습니다.
Service는 기능 패키지 바로 아래(`shelter/ShelterService.java`)에 두고, 나머지는 하위 패키지로 나눕니다 (팀 공통 구조).
URL·필드 이름·상태코드는 **API 명세서 5.2.1**(팀 공통)을 따릅니다.

```
com.disasterinfo.eodiisseo
├─ <기능>/                     shelter, route, dashboard, notification, ai.chat …
│  ├─ XxxService.java              비즈니스 로직·트랜잭션 (기능 패키지 바로 아래)
│  ├─ controller/  XxxController   HTTP 입출력만. 요청 DTO 검증(@Valid) 후 Service 호출, 응답 DTO를 그대로 반환
│  ├─ dto/         XxxRequest / XxxResponse   API 요청·응답 규격 (record, 명세서 필드 이름 그대로)
│  ├─ entity/      Xxx             저장 모델 (JPA Entity)
│  ├─ repository/  XxxRepository   데이터 접근 (Spring Data JPA)
│  └─ port/ · adapter/            (필요 시) 다른 기능·외부 의존을 인터페이스로 분리 — dashboard, ai 참고
├─ integration/<제공처>/        외부 API Client + 외부 규격 DTO (TmapClient, SafetydataClient …)
├─ collection/                 외부 재난 데이터 수집·스케줄링
└─ common/
   ├─ response/                ErrorBody {code, message, traceId}, GeoPoint {latitude, longitude}
   ├─ exception/               ErrorCode, BusinessException, ExternalApiErrors, GlobalExceptionHandler
   ├─ config/                  TraceIdFilter(요청 추적 ID), WebConfig(CORS)
   └─ util/                    GeoUtils(직선거리), UuidV5(원본 키 → 고정 UUID)
```

### 의존 규칙

- 호출 방향은 `Controller → Service → Repository / integration Client` 한 방향입니다. 역방향·계층 건너뛰기(Controller → Repository)는 하지 않습니다.
- 다른 기능의 데이터가 필요하면 그 기능의 **Service**를 호출합니다. 다른 기능의 Repository를 직접 쓰지 않습니다. 예: `route.RouteService`는 대피소를 `shelter.ShelterService.getShelter()`로 가져옵니다.
- Entity는 Controller 응답으로 반환하지 않고, 외부 응답 DTO(`integration/*`)를 Entity나 API 응답으로 그대로 쓰지 않습니다. 변환은 Service가 합니다.
- 저장할 데이터가 없는 기능은 Repository를 두지 않습니다. 예: `route`는 경로를 요청 시점에 계산하므로 `RouteService`와 controller/dto만 있습니다.
- 계층 패키지(repository, entity …)는 실제 코드가 생길 때 만듭니다.

### 응답과 오류 (API 명세서 "공통 타입과 상태 계약")

- 성공: Controller가 응답 DTO를 **그대로** 반환합니다 (감싸지 않음). 예: `{"baseLocation": {...}, "searchedRadiusKm": 1, "shelters": [...]}`
- 실패: Service·Client에서 `throw new BusinessException(ErrorCode.SHELTER_NOT_FOUND)` → GlobalExceptionHandler가 ErrorCode의 HTTP 상태로 변환
  → `{"code": "SHELTER_NOT_FOUND", "message": "대피소를 찾을 수 없습니다.", "traceId": "…"}`
- `traceId`는 요청마다 `TraceIdFilter`가 만들며, 응답 헤더 `X-Trace-Id`로도 내려갑니다.
- 내부 ID는 UUID 문자열, 좌표 필드는 `latitude`/`longitude`입니다.

| 상황 | HTTP | code |
|---|---|---|
| 검증 실패·파라미터 누락·UUID 형식 오류 | 400 | `INVALID_INPUT` |
| 없는 URL | 404 | `NOT_FOUND` |
| 없는 대피소 | 404 | `SHELTER_NOT_FOUND` |
| 외부 API 오류 응답·인증 실패·키 미설정·파싱 실패 | 502 | `EXTERNAL_API_ERROR` / `EXTERNAL_API_NOT_CONFIGURED` |
| 유효한 경로선 없음 | 502 | `ROUTE_NOT_FOUND` |
| 외부 API 시간 초과 | 504 | `EXTERNAL_API_TIMEOUT` |
| 예상하지 못한 오류 | 500 | `INTERNAL_ERROR` |

기능별 오류는 `ErrorCode`에 접두어(`ROUTE_`, `SHELTER_` …)를 붙여 추가합니다.
명세의 429 `RATE_LIMITED`와 인증(Bearer)은 로그인(AUTH) 구현 후 적용합니다.

### 구현된 API

| API ID | Method·URL | Controller → Service → 외부/저장소 |
|---|---|---|
| API-SHELTER-001 | `GET /api/v1/shelters/nearby?latitude&longitude` | `ShelterController` → `ShelterService` → `SafetydataClient`(SD-001), `ShelterRepository` |
| API-SHELTER-002 | `GET /api/v1/shelters/{shelterId}` | `ShelterController` → `ShelterService` → `ShelterRepository` |
| API-ROUTE-001 | `GET /api/v1/routes/shelters/{shelterId}?originLatitude&originLongitude` | `RouteController` → `RouteService` → `ShelterService`, `TmapClient` |

새 기능을 만들 때 이 흐름을 따라 작성합니다. 명세 계약(URL·필드·오류 형식)은 `ApiContractTest`로 검증합니다.

**DB 연동 전 임시 구조**: 대피소는 요청 시 공공데이터(SD-001)를 조회해 `InMemoryShelterRepository`(서버 메모리)에 보관합니다.
shelterId는 원본 키로 만든 UUID v5라 재시작해도 같은 대피소는 같은 ID입니다. 다만 재시작 직후에는 주변 조회를 한 번 해야 상세·경로 조회가 됩니다(그 전엔 404).
DB가 준비되면 `ShelterRepository`를 JPA 구현으로 바꾸고, 공공데이터 조회는 수집(collection)으로 옮깁니다.

**명세에 없어 등록 검토가 필요한 것**: ROUTE-001 응답의 `guides`(TMAP 안내지점·문구 — 처리 내용 ⑨ "추가 이동정보"에 해당).

## 패키지별 현황

- `auth`, `disaster`: controller/service/repository/entity/dto 골격. Entity·Repository는 스키마 확정 후 JPA 매핑을 추가합니다.
- `disaster.mapper`: 정규화 과정의 매핑을 위한 인터페이스 골격입니다.
- `collection`: 외부 데이터 수집, 수집 상태와 스케줄링을 담당합니다. 현재 자동 실행은 등록하지 않습니다.
- `disaster`: 정규화, 중복판정, 재난 통합과 상태 관리를 담당합니다.
- `shelter`, `route`: 위 "구현된 API" 참고.
- `dashboard`, `notification`, `ai.chat`, `ai.summary`: 팀원 브랜치(`feature/ai-dashboard-noti`)에서 구현 중.
- 나머지 기능(area, checklist, group, location, ops, weather, ai.resource)은 `XxxService` 골격만 있습니다.

외부 응답 DTO를 Entity로 사용하거나 Entity를 Controller 응답으로 반환하지 않습니다.

## 로컬 PostgreSQL과 전체 DDL

기존 PostgreSQL 17에 pgvector를 빌드하고 Audit DB에서 실제 벡터 통합 테스트를 실행하려면 [Windows pgvector 재현 절차](docs/windows-pgvector.md)를 참고하세요.

### 백업 확인 후 개발 DB를 실행하는 절차

개발용 실행 스크립트는 55432의 `eodiisseo_local`에 고정되며 공개 공급처 호출, OAuth 제공처, Ollama, FCM과 런타임 Worker를 기본 실행에서 끈다. Flyway의 canonical·owned-runtime 위치를 지정하며 마이그레이션은 명시적인 `-ApplyApprovedMigrations`에서만 적용한다. `-EnableDomainHttp`는 인증 브리지, 소유 런타임과 알림 설정 저장소를 연다.

먼저 기존 개발 DB의 읽기 전용 백업을 확보하고, Audit의 별도 DB에 복원해 Flyway 및 JPA 검증을 통과시킨다. 이미 적용된 Flyway 이력과 예정 버전, 복원 결과를 확인한 후에만 실제 개발 DB에 적용한다. `eodiisseo_app`의 연결 자격을 먼저 확인하고 비밀번호는 로컬 비밀 설정이나 실행 프로세스 환경으로 주입한다.

```powershell
# 검토가 끝난 개발 DB에 처음 적용할 때만 실행
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Run-LocalBackend.ps1 -EnableDomainHttp -ApplyApprovedMigrations

# 이후에는 -ApplyApprovedMigrations 없이 시작
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Run-LocalBackend.ps1 -EnableDomainHttp

# 익명 접근은 각 경로에서 HTTP 401이어야 한다
curl.exe -i http://127.0.0.1:8080/api/v1/members/me
curl.exe -i http://127.0.0.1:8080/api/v1/disasters
curl.exe -i http://127.0.0.1:8080/api/v1/notification-settings
curl.exe -i -X POST http://127.0.0.1:8080/api/v1/ai/guidance
```

기존 테스트 멤버 세션이 있으면 해당 세션으로 재난 목록과 알림 설정을 확인한다. 공식 수집 근거가 없으면 재난 목록의 503은 예상 동작이다. 외부 로그인 없이 신규 계정과 API 성공 경로를 검증할 때는 합성 인증을 갖춘 폐기용 통합 테스트를 사용한다.

저장소 루트에서 다음 명령을 실행합니다. Windows 사용자 경로에 PostgreSQL 17.11과 PostGIS 3.6.2를 설치하며 시스템 서비스는 등록하지 않습니다.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Install-LocalDatabase.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Start-LocalDatabase.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Start-LocalDatabase.ps1 -Audit
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Test-LocalDatabase.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Run-LocalBackend.ps1
```

- 개발 DB: `127.0.0.1:55432/eodiisseo_local`, 계정 `eodiisseo_app`. 비밀번호와 JWT 키는 최초 실행 시 생성해 Git에서 제외되는 루트 `.env`에 저장합니다. 기존 `.env`는 덮어쓰지 않습니다.
- 테스트 클러스터: `127.0.0.1:55433`. 별도 데이터 경로이며 `eodiisseo_audit`는 이 클러스터의 loopback에서만 비밀번호 없이 접속합니다. 개발 DB의 사용자 데이터를 테스트에 사용하지 않습니다.
- 설치 경로: `%LOCALAPPDATA%/eodiisseo/postgresql17`. 테스트가 만드는 `eodiisseo_verify_*` DB와 `audit_*` 스키마는 해당 테스트가 정리합니다.
- 종료: `Stop-LocalDatabase.ps1`, 테스트 DB는 같은 명령에 `-Audit`를 추가합니다. 데이터 디렉터리는 삭제하지 않습니다. Windows 로그인 후 필요할 때 시작 스크립트를 다시 실행합니다.
- 백엔드 종료: `powershell -NoProfile -ExecutionPolicy Bypass -File backend/scripts/database/Stop-LocalBackend.ps1`. 이 스크립트로 시작한 로컬 Java 프로세스만 확인 후 종료합니다.

**새 DB의 기준은 `db/migration`의 Flyway SQL입니다.** ERD 4.2.1의 36개 테이블·공간 제약·트리거·설명과 인증 제한용 보조 테이블을 생성합니다. 최초 세 번의 migration은 전체 스키마, 요청 제한, 공식자료 기반 체크리스트·제공처 데이터입니다. PostGIS 확장은 시작 스크립트가 관리자 계정으로 미리 설치하며 앱 계정은 superuser가 아닙니다. 서버 시작 시 JPA `validate`로 실제 테이블과 엔터티도 확인합니다.

`db/assigned/V2026101601`~`1605`는 기존 이력과 기존 격리 테스트를 위해 보존하지만 기본 실행 경로에서는 제외합니다. 독립 DDL과 새 마이그레이션을 같은 DB에 중복 실행하지 마세요. 기존 assigned 이력이 있는 DB를 자동 전환하거나 baseline/repair/clean하지 않습니다. 그런 DB는 별도의 현황 조사와 전환 migration이 필요합니다.

`Test-LocalDatabase.ps1`는 기존 타 기능 audit 테스트가 직접 만드는 최소 스키마에서는 Flyway를 끄고, `CanonicalDatabaseIntegrationTest`에서는 완전히 새 DB에 실제 production migrations를 명시적으로 실행합니다. 따라서 최소 fixture와 실제 전체 스키마 검증이 섞이지 않습니다. Docker 전용 테스트와 실제 Ollama 호출 테스트는 각각 해당 환경이 있어야 실행됩니다. [로컬 Ollama 실행과 RAG 검증](docs/local-ollama-audit.md)

공식 행정구역 데이터의 변환과 검증, OPS 적재 리허설은 격리 Audit DB에서 실행합니다. [행정구역 검증 가이드](docs/administrative-area-audit.md)

API 키는 `.env`에 `KMA_SERVICE_KEY` 또는 `DATA_GO_KR_SERVICE_KEY`, `GOOGLE_CLIENT_IDS`, `KAKAO_APP_ID` 등으로 별도 설정합니다. 키·토큰·DB 비밀번호는 커밋하지 않습니다. 실제 사용자 로그인은 앱에서 얻은 Google ID token 또는 Kakao access token으로 확인해야 합니다.

체크리스트 seed는 공식 지진·호우·산불 행동요령을 앱용으로 요약하고 원문 URL·확인시각을 함께 저장합니다. 공식 행정경계·재난·수집 성공 이력·운영자 계정은 임의로 만들지 않습니다. 관리자의 수집 접수는 수집 담당 `ShelterRefreshGateway` 구현 연결 전까지 503입니다. 대피소 저장소가 아직 메모리 구현이라는 점도 DDL 작성만으로 변경되지 않습니다.

## 담당 기능 연결과 실제 검증

로컬 `.env`의 `AUTH_BRIDGES_ENABLED=true`로 기존 다른 담당 인터페이스의 구현을 켭니다. `auth/config/AuthenticationPortsConfiguration`은 대시보드·AI 요약·AI 답변·알림 인증을 제공하고 `weather/adapter/DashboardWeatherAdapter`는 같은 날씨 서비스의 캐시·오래된 자료·실패 정책을 사용합니다. 다른 기능의 HTTP 컨트롤러를 대신 구현하지는 않습니다.

`SessionAccessService`는 ACTIVE 회원, 세션 소유자, 만료, 폐기 상태를 DB에서 재검사합니다. AI 저장 콜백은 같은 DataSource/TransactionManager에 참여해야 하며 회원→세션 잠금 순서를 사용합니다. 별도 커넥션이나 비동기 스레드에서 콜백 저장을 실행하면 트랜잭션 보호를 받을 수 없습니다. 실제 HTTP/JPA 통합 테스트는 일반 회원의 관리자 접근 403, 현재 OPS 권한 반영, 입력 오류 400, 갱신 거부 401, 로그아웃 후 접근 차단, 탈퇴 시 AI 삭제·OPS 회수·지연 저장 거부를 확인합니다.

체크리스트는 seed와 실제 완료 상태를 확인하고, 그룹은 정원 10명·회원당 3개 동시 가입·관리자 이관·공식 경계점 포함·위치 동의 철회 시 좌표 비공개를 실제 PostGIS에서 검사합니다. 날씨 DB 테스트는 동일 격자 캐시, 제공처 실패 시 제한된 이전 자료 반환, 3시간 경과 자료 거부를 확인합니다. 실제 기상청 호출은 `.env`에 키가 있을 때 `KmaLiveIntegrationTest`가 실행하며 HTTP 디버그 URI에 인증키가 남지 않게 합니다.

Google/Kakao의 실제 로그인 성공은 앱이 제공하는 유효한 사용자 토큰이 추가로 필요합니다. 수집 worker·실제 운영 행정경계 적재·타 담당 HTTP API는 해당 담당과 연결해야 하며 DB 생성이나 테스트 통과를 그 연결 완료로 취급하지 않습니다.

## 대피소·경로 보완

`GET /api/v1/shelters/nearby?interestAreaId=<UUID>`는 인증 회원의 관심지역인지 확인하고 admin_area의 실제 중심 좌표를 사용한다. 타인 소유는 403, 삭제/없는 ID는 404, 실제 중심 좌표가 없거나 비활성 지역이면 503 AREA_LOCATION_UNAVAILABLE다. 좌표를 함께 주면 소유권을 검증한 뒤 좌표를 우선하며, 이 조회로 GPS를 저장하지 않는다.

`GET /api/v1/routes/shelters/{UUID}`는 공통 Bearer 인증 뒤 DB 공유 카운터로 회원당 분당 10회까지 허용한다. 초과 요청은 429 RATE_LIMITED이며, 외부 API 실패도 횟수에 포함한다. 분 경계에서 새 창을 시작하고 다른 회원의 한도와 분리된다. TMAP의 잘못된 좌표·좌표 배열·음수 거리/시간은 500 대신 502로 처리하며, 미사용 대피소는 기존 저장소 정책대로 조회·경로 대상에서 제외한다.

실 TMAP 검증은 `EODIISSEO_LIVE_TMAP_TESTS=true`와 `TMAP_APP_KEY`가 있을 때만 실행된다. 경로는 보행 안내이며 재난 피해범위를 피하는 안전 경로를 보장하지 않는다.

대피소 주변 조회는 기본적으로 worker가 저장한 DB 자료만 읽는다. 화면 조회마다 외부 API를 다시 호출하지 않아 공용 키의 호출 한도를 소진하지 않는다. 이전의 요청 시 갱신 방식이 꼭 필요할 때만 `SHELTER_REFRESH_ON_QUERY=true`로 명시하며, 일반 운영값은 false다. 최초 실행에는 먼저 수집 worker로 자료를 적재해야 한다.
