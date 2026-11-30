# 재난정보 수집 및 대시보드 연동

## HTTP 계약

기존 Bearer 인증을 사용한다. 공식 발표, 재난문자, 위험 예보, 검증된 사건은 각각의 의미와 식별자를 유지한다.

- `GET /api/v1/disasters/disaster-messages?page=0&size=20&disasterType=산불&recipientRegionId=11140&fromDay=2026-11-29&toDay=2026-11-30`
  날짜는 KST 기준 양끝 포함이며 기본은 어제부터 오늘까지다. 최대 31일, 페이지 크기 1~100, 생성시각 최신순이다. 지역 필터는 공급처가 보낸 코드를 정확히 비교한다. 사용자 위치의 피해나 행정구역 경계와 연결하지 않는다.
- `GET /api/v1/disasters/disaster-messages/{messageId}`
  직전 목록의 UUID를 사용한다. 같은 공급처 SN의 수정본은 같은 UUID와 증가하는 `revision`으로 반환한다. `officialPayload`에 저장된 공급처 필드와 메시지 개행을 포함한다. 생성시각 형식이 확인되지 않은 원본은 기간 목록에서 제외돼도 ID 상세 조회로 보존된다.
- `GET /api/v1/disasters/wildfire-risk?regionCode=11110`
  선택 필드는 공급처 시군구 코드 5자리다. 현재 유효한 값, 예정 값, 만료 값 순으로 지역당 하나를 선택한다. `analysisAt`은 공급처 기준시각이고 `collectedAt`은 시스템 수집시각이다. `validUntil`은 문서상 3시간 간격을 적용한 표시 종료시각이다. 예보 구간이 비어 있으면 값을 보간하지 않는다. [국립산림과학원 산불위험예보 정보](https://www.data.go.kr/data/15084817/openapi.do)
- `GET /api/v1/dashboard`
  기존 필드에 `officialFeeds`를 추가한다. `earthquakes`, `weatherWarnings`에는 기존 공식 발표 모델을 사용하고, 같은 리비전에서 사용할 수 있는 최신 요약은 `latestSummary`로 반환한다. `disasterMessages`, `wildfireMessages`, `wildfireRisk`를 개별 표시한다. `wildfireIncidents.dataStatus=CONTRACT_UNVERIFIED`는 실제 산불 발생정보 공급처 미연결을 의미한다. 패널의 장애는 다른 패널과 기존 대시보드 결과에 전파되지 않는다.

```json
{
  "messages": [
    {
      "messageId": "954afc55-1d51-4ac8-95ae-4669695ccd87",
      "announcementKey": "9001",
      "revision": 2,
      "classification": "OFFICIAL_DISASTER_MESSAGE",
      "collectedAt": "2026-11-30T01:15:00Z",
      "organization": "행정안전부 긴급재난문자",
      "sourceUrl": "https://www.safetydata.go.kr/V2/api/DSSP-IF-00247",
      "officialPayload": {
        "SN": "9001",
        "CRT_DT": "2026/11/30 10:05:00",
        "DST_SE_NM": "산불",
        "RCPTN_RGN_ID": "11140",
        "MSG_CN": "표시 예시"
      }
    }
  ],
  "page": 0,
  "size": 20,
  "hasNext": false,
  "fromDay": "2026-11-29",
  "toDay": "2026-11-30",
  "collectionStatus": "RECENT_SUCCESS",
  "lastRunFinishedAt": "2026-11-30T01:15:00Z",
  "coverage": "UNVERIFIED"
}
```

기간 내 관측된 기록이 없으면 `messages: []`와 수집 상태를 함께 표시한다. 최근 수집 성공만으로 조회 기간 전체의 제공 범위를 보장하지 않는다.

```json
{
  "classification": "WILDFIRE_RISK_FORECAST",
  "collectionStatus": "SUCCESS",
  "lastRunFinishedAt": "2026-11-30T09:10:00Z",
  "organization": "산림청 국립산림과학원",
  "sourceUrl": "https://www.data.go.kr/data/15084817/openapi.do",
  "forecasts": [{
    "regionCode": "11110",
    "revision": 1,
    "analysisAt": "2026-11-30T09:00:00Z",
    "validUntil": "2026-11-30T12:00:00Z",
    "collectedAt": "2026-11-30T09:10:00Z",
    "phase": "CURRENT",
    "stale": false,
    "officialPayload": {"sigucode": 11110, "analdate": "2026-11-30 18", "meanavg": 28}
  }]
}
```

## 활성화

기존 운영 `CollectionService`와 `CollectionRecordWriter`를 유지한다. `V2026113003__official_announcement_alert_candidates.sql`은 발송 보류 후보를 저장한다. `V2026113004__wildfire_risk_collection_source.sql`은 비활성 위험 예보 제공처를 등록한다.

| 설정 | 기본값 | 적용 범위 |
| --- | --- | --- |
| `COLLECTION_KMA_PRIORITY_DETAIL_BUDGET_ENABLED` | false | 신규·변경 특보의 상세 호출에만 남은 KST 시간과 기본 수집 주기를 적용한다. 기존 상세의 갱신에는 고정 예약량을 사용한다. |
| `COLLECTION_KMA_BASIC_PAGES_PER_RUN` | 1 | 정시 기본 수집 1회당 보호할 페이지 추정값이다. 실제 운영 페이지 수를 측정해 설정한다. 전체 한도를 증액하지 않는다. |
| `COLLECTION_FOREST_WILDFIRE_RISK_ENABLED` | false | `FOREST_SERVICE_KEY`, 공식 `FOREST_BASE_URL`, 대상 코드, 양수인 호출 한도, 활성 DB 제공처가 모두 필요하다. |
| `COLLECTION_FOREST_REGION_CODES` | 빈 값 | 쉼표로 구분한 공급처 시군구 코드. 최대 30개이며 각 코드에 별도 페이지 조회를 사용한다. |
| `COLLECTION_FOREST_WILDFIRE_RISK_DAILY_LIMIT` | 0 | 실제 계정 허용량을 확인한 뒤 할당한다. KST 기준이고 페이지마다 저장한다. |
| `COLLECTION_ANNOUNCEMENT_ALERT_INTAKE_ENABLED` | false | 최초 수집과 과거·재수집·리비전 변경을 제외하고 새 공식 발표를 보류 후보로 기록한다. |
| `COLLECTION_SAFETYDATA_EARTHQUAKE_SHELTER_ENABLED` | false | 기존 Worker의 대피소 호출을 제어한다. |

배포 전 기존 Flyway 위치와 백업을 확인하고 Java 21 후보를 사용한다. 위험 예보를 활성화하기로 결정하면 계정 호출 한도와 지역 목록을 설정하고, 승인된 DB 작업으로 `data_source.endpoint_key='FOREST_WILDFIRE_RISK'`의 `active`를 켠다. 자체 호출 한도는 제공처 또는 인증키를 공유하는 다른 서비스의 한도를 대신하지 않는다. 기존 FCM 운영 활성화는 실기기 검증과 사용자 승인 이후로 유지한다.

## 제한 및 롤백

- 긴급재난문자의 수신 대상과 긴급 단계는 피해 지역이나 피해 심각도로 승격하지 않는다. 산불 문자열만으로 사건을 생성하지 않는다. 기존 지진 정규화 서비스만 검증된 사건의 입력으로 유지한다.
- 실제 산불 발생·진화 피드에는 전용 이용 신청이 필요하다. 이 작업 환경에는 `SAFETYDATA_WILDFIRE_KEY`가 없다. 기존 검사기가 식별 범위, 상태·종료 기준, 수정·삭제, 지역 코드의 역할과 개인정보 범위를 미확인으로 유지한다. [행정안전부 산불정보](https://safetydata.go.kr/disaster-data/view?dataSn=882)
- 공식 발표 알림의 수신 지역을 검증할 자료가 확보되기 전에는 `RECIPIENT_MAPPING_UNVERIFIED` 후보가 FCM 대기열로 들어가지 않는다. 공식 발표에 대한 사용자별 수신 판정·발송·이력 노출은 추가 검증과 구현이 필요하다. 기존 검증 사건용 알림 시스템은 기존 데이터와 동작을 유지한다.
- 새 플래그를 끄면 예보 호출, 동적 예산, 알림 후보 기록을 중지할 수 있다. 예보 제공처를 켰다면 이전 JAR로 바꾸기 전에 비활성화한다. 이전 JAR에는 해당 제공처 계약이 없다. 신규 SQL을 이전 JAR의 기존 Flyway 위치에 추가 파일시스템 위치로 제공하는 방식은 적용 이력과 SQL 바이트를 대조한 뒤 격리 DB에서 먼저 검증한다. 운영 데이터와 Flyway 이력을 삭제하지 않는다.
