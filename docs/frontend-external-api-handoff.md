# 외부 API 및 FCM 프런트엔드 인수인계

## 대피시설

`GET /api/v1/shelters/nearby?latitude=37.5006&longitude=127.0364&purpose=FLOOD`를 사용한다. 기존 좌표 및 `interestAreaId` 입력을 지원한다. 목적을 생략하면 기존과 같이 지진 옥외대피장소를 반환한다. 목적 값은 `EARTHQUAKE_IMMEDIATE`, `EARTHQUAKE_STAY`, `FLOOD`, `WILDFIRE`, `CIVIL_DEFENSE`다.

응답은 `baseLocation`, `searchedRadiusKm`, `shelters`를 유지한다. 각 시설에 `shelterId`, `name`, `address`, `latitude`, `longitude`, `distanceMeters`와 `shelterType`, `organization`, `updatedAt`, `underground`, `collectedAt`이 있다. `updatedAt`은 확인된 제공처 수정 시각이며 null일 수 있다. `collectedAt`은 서버 수집 시각이다. `distanceMeters`는 직선거리다. 시설 목록은 현재 입장 가능 여부나 이동 경로의 안전성을 보장하지 않는다. 지도나 기존 경로 조회에는 기존과 동일하게 `shelterId`를 사용한다.

`FLOOD`는 지상으로 확인된 이재민 임시주거시설만 반환한다. 최대 조회 반경 안에 지하 여부 미확인 시설이 있으면 `"recommendationLimit":{"hasUnverifiedFacilities":true,"reason":"UNDERGROUND_STATUS_UNVERIFIED"}`가 함께 반환된다. 목록이 비어 있어도 제한 사유는 표시할 수 있다. 미확인 시설이 없으면 국내 조회의 `hasUnverifiedFacilities`는 false, `reason`은 null이다. 다른 목적이나 국내 범위 밖 좌표에서는 `recommendationLimit`이 null이다.

### 수집 활성화

- 시설별 `COLLECTION_<SOURCE>_ENABLED`와 명시적인 `COLLECTION_<SOURCE>_DAILY_LIMIT`이 필요하다. 한도 기본값은 0이다. 페이지 크기 `COLLECTION_<SOURCE>_PAGE_SIZE`의 애플리케이션 기본값은 100이다. 민방위 제공처의 문서상 최대값은 100이며, Safetydata 3종의 최대값과 시설별 계정에 적용된 일일 호출량은 미확인 상태다. [민방위대피시설 조회서비스](https://www.data.go.kr/data/15155067/openapi.do)
- 개별 인증키는 공급처별 원장으로 집계한다. 같거나 공유로 선언한 Safetydata 인증키는 `SAFETYDATA` 원장으로 집계한다. 공유 시설 수집에는 `COLLECTION_SAFETYDATA_DAILY_LIMIT`과 양수인 `COLLECTION_SAFETYDATA_MESSAGE_RESERVE`를 설정한다. 시설 페이지는 공용 한도에서 재난문자 예약분을 제한 값으로 사용하며 시설별 한도도 함께 적용된다.
- 첫 페이지의 전체 건수로 당일 수집 가능성을 확인한다. 고정 한도로 전체 수집이 불가능하면 `COLLECTION_SHELTER_SNAPSHOT_EXCEEDS_DAILY_LIMIT`을 기록하고 그날 자동 재시도를 중지한다. 제공처에서 전체 스냅샷의 동일 버전을 보장하는 계약이 확인되기 전에는 날짜를 넘겨 페이지를 이어 붙이지 않는다.
- SD-003 실응답 표본에는 지상·지하 구분, 사용구분, 수정시각 필드가 없었다. 별도 자료와 시설 ID를 검증해 연결할 수 있을 때까지 지하 여부가 null이다. SD-001 및 SD-002의 `USE_SE_CD=1`은 시설 목록 노출에 사용한다. 민방위의 `OPER_STTS=사용중`과 빈 `RMV_YMD`는 목록 노출 조건이다. 출처가 알 수 없는 상태나 위치를 반환하면 기존 시설도 조회에서 보류하고 원본은 보존한다. [이재민 임시주거시설](https://safetydata.go.kr/disaster-data/view?dataSn=1341) · [민방위대피시설 표준데이터](https://www.data.go.kr/data/15021098/standard.do)
- SD-002의 `LAST_MODF_DT`, 민방위의 `LAST_MDFCN_PNT`는 확인된 형식을 한국 시각으로 해석한다. 민방위의 `DAT_UPDT_PNT`는 데이터셋 갱신 기준으로, 시설별 최종수정시각의 대체값으로 쓰지 않는다. [지진겸용 임시주거시설](https://www.data.go.kr/data/15143248/openapi.do) · [민방위대피시설 조회서비스](https://www.data.go.kr/data/15155067/openapi.do)

## 공식 발표와 재난문자

- `GET /api/v1/dashboard`의 `officialFeeds`에서 `weatherWarnings`, `disasterMessages`, `wildfireRisk` 등을 표시할 수 있다. 응답의 조회 상태와 기준 시각을 함께 표시하고, 출처별 오류나 오래된 자료를 정상 빈 결과와 구분한다.
- `GET /api/v1/disasters/disaster-messages`와 `GET /api/v1/disasters/disaster-messages/{id}`에서 기존 목록·상세 계약을 사용한다. 추가 `recipientMapping`은 표시용이다. `routingVerified=false`인 배정 정보로 실제 영향권이나 푸시 수신자를 확정하지 않는다.
- 기존 `GET/PATCH /api/v1/members/me/ai-consent`를 사용한다. PATCH 본문 예시는 `{"consented":true}`이며 철회에는 `false`를 보낸다. `POST /api/v1/ai/guidance`는 서버가 반환한 `conversationId`가 있는 경우에만 다음 요청에 이를 전달할 수 있다.

## 홈 화면 사건 조회, 공식 발표 및 안심그룹

- 대시보드의 추가 `majorDisastersDataStatus`는 사건 수집 근거를 표시한다. `NOT_STARTED`, `FAILED`, `PARTIAL`, `STALE`, `COVERAGE_UNVERIFIED`, `PARTIAL_COVERAGE`, `STALE_OR_UNVERIFIED`, `LATEST`, `VERIFIED_EMPTY`, `UNAVAILABLE`을 처리한다. 전체 재난 범위를 검증할 수 없는 운영 상태에서는 빈 목록이어도 `VERIFIED_EMPTY`를 기대하지 않는다. `officialFeeds`의 각 영역은 독립적으로 표시한다.
- 공식 지진 발표·특보 상세는 `GET /api/v1/disasters/official-notices/{noticeId}`, 요약은 같은 경로의 `/summary`다. 원본 리비전과 요약 리비전이 일치할 때만 함께 표시한다. 재난문자 목록은 `GET /api/v1/disasters/disaster-messages`, 상세는 뒤에 `/{id}`를 붙인다.
- `GET /api/v1/disasters/wildfire-risk?regionCode=41150`의 `collectionStatus`는 공급처 최근 실행 상태다. 추가 `dataStatus`는 `NOT_COLLECTED`, `NO_VALID_FORECAST`, `EXPIRED`, `AVAILABLE`, `FAILED`, `RUNNING`, `NOT_STARTED`, `INACTIVE`를 구분한다. 지역별 성공 기록이 없으면 빈 응답으로부터 해당 지역의 위험 부재를 표시할 수 없다. `phase`, `analysisAt`, `validUntil`을 함께 표시한다.

- `GET /api/v1/disasters?status=OCCURRED&page=0&size=100`과 `status=ONGOING`은 검증된 **사건** 목록이다. 한 요청이 실패해도 다른 요청이나 공식 발표의 성공 결과는 각 영역에 표시할 수 있다. HTTP 503, 수집 오류 또는 미검증 범위에서는 전국 경보·주의보 없음 문구를 표시하지 않는다.
- `GET /api/v1/dashboard`의 `officialFeeds.weatherWarnings`와 `officialFeeds.disasterMessages`에는 각각 기상특보 발표와 재난문자가 들어간다. 상세한 별도 목록은 `GET /api/v1/disasters/official-notices?source=KMA_WARNING`과 기존 재난문자 API를 사용한다. 지진 발표는 같은 경로의 `source=KMA_EARTHQUAKE`를 사용한다. 각 영역의 `dataStatus`와 자료 범위를 함께 표시한다. 특보의 발표·변경·해제, 재난문자 수신지역, 산불 위험예보를 실제 피해 사건 또는 영향지역으로 표시하지 않는다.
- 안심그룹의 기존 `members/disaster-status` 응답은 `status`와 `locationStatus`를 유지한다. 추가 `impactReason`은 위치 미제공·미공유(`LOCATION_NOT_AVAILABLE`), 위치 오래됨(`LOCATION_STALE`), 수집 미시작·실패·불완전·오래됨(`COLLECTION_NOT_STARTED`, `COLLECTION_FAILED`, `COLLECTION_INCOMPLETE`, `COLLECTION_STALE`), 공식 영향지역 미확보(`OFFICIAL_IMPACT_AREA_UNAVAILABLE`), 판정 범위 미검증(`IMPACT_COVERAGE_UNVERIFIED`)을 구분한다. `INSIDE_AFFECTED_AREA`일 때 사유는 null이다. 범위 완전성이 검증되기 전에는 밖 판정을 내리지 않는다. 밖 판정을 향후 지원하더라도 특정 판정 범위에만 해당한다.
- 날씨의 `observedAt`은 기온·강수 실황의 기준 시각이다. `skyIssuedAt`은 적용된 초단기예보 발표 시각이며, `skyValidAt`은 하늘 상태의 유효시각이다. 유효한 SKY가 없을 때 두 필드는 null이며, `weatherCode=UNKNOWN`을 맑음으로 표시하지 않는다. 기존 `weatherCode`, `weatherText`, `temperature`, `stale` 계약은 동일하다.

## Android FCM 설정 및 검증 절차

1. Firebase 프로젝트에 운영 Android 패키지명으로 앱을 등록한다. Android 빌드에 해당 프로젝트의 `google-services.json`을 연결하고, 사용 중인 알림 SDK 설정을 적용해 네이티브 앱을 빌드한다. 앱에 Firebase 서버 서비스 계정 파일을 포함하지 않는다.
2. Android 알림 채널을 만든 다음 사용자 권한과 앱 수신 설정을 확인한다. 같은 Firebase 프로젝트의 **네이티브 FCM 등록 토큰**을 구한다. Expo 푸시 토큰이나 iOS의 APNs 토큰을 이 API에 그대로 보내지 않는다.
3. 인증된 요청으로 `PUT /api/v1/notification-devices/{deviceId}`에 `{"fcmToken":"<native FCM token>","platform":"ANDROID"}`를 보낸다. 설치별 식별자를 유지하고 토큰이 갱신되면 같은 경로에 PUT한다. 토큰은 로그에 남기지 않는다. 수신 해제 또는 로그아웃으로 세션이 폐기되기 전에 `DELETE /api/v1/notification-devices/{deviceId}`를 호출한다. 성공 응답은 HTTP 204다. 서버 수신 설정은 `GET/PATCH /api/v1/notification-settings`를 사용한다.
4. 백엔드 알림 저장·토큰 암호화 설정을 확인한다. 서버 FCM 송신을 검증할 때는 격리 환경에만 `EODIISSEO_FCM_ENABLED=true`와 읽기 전용 서비스 계정 파일 경로 `FCM_SERVICE_ACCOUNT_PATH`를 설정한다. 토큰 암호화 키 파일 경로는 `EODIISSEO_NOTIFICATION_TOKEN_KEY_PATH`로 지정한다. 앱과 서버의 Firebase 프로젝트가 일치해야 한다.
5. 등록·갱신·해지와 알림 권한 거부를 시험한 뒤, 승인된 시험용 기기로 포그라운드·백그라운드·앱 종료 상태에서의 수신 및 탭 이동을 확인한다. 기존 재난 사건 알림의 `data.disasterId`가 유효한 경우 기존 상세 화면으로 이동한다.

현재 백엔드에서 신규 공식 발표 알림은 보류 후보로만 저장된다. 실기기 발송, iOS·웹 푸시 및 공식 발표 알림 탭 이동은 별도 검증이 필요하다.
