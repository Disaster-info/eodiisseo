# 외부 API 및 FCM 프런트엔드 인수인계

## 대피시설

`GET /api/v1/shelters/nearby?latitude=37.5006&longitude=127.0364&purpose=FLOOD`를 사용한다. 기존 좌표 및 `interestAreaId` 입력과 목적을 생략하는 요청도 지원한다. 목적 값은 `EARTHQUAKE_IMMEDIATE`, `EARTHQUAKE_STAY`, `FLOOD`, `WILDFIRE`, `CIVIL_DEFENSE`다.

응답은 `baseLocation`, `searchedRadiusKm`, `shelters`를 유지한다. 각 시설에 `shelterId`, `name`, `address`, `latitude`, `longitude`, `distanceMeters`와 추가 필드 `shelterType`, `organization`, `updatedAt`, `underground`가 있다. 확인할 수 없는 추가 필드는 null일 수 있다. `distanceMeters`는 직선거리다. 시설 목록은 현재 입장 가능 여부나 이동 경로의 안전성을 보장하지 않는다. 지도나 기존 경로 조회에는 기존과 동일하게 `shelterId`를 사용한다.

## 공식 발표와 재난문자

- `GET /api/v1/dashboard`의 `officialFeeds`에서 `weatherWarnings`, `disasterMessages`, `wildfireRisk` 등을 표시할 수 있다. 응답의 조회 상태와 기준 시각을 함께 표시하고, 출처별 오류나 오래된 자료를 정상 빈 결과와 구분한다.
- `GET /api/v1/disasters/disaster-messages`와 `GET /api/v1/disasters/disaster-messages/{id}`에서 기존 목록·상세 계약을 사용한다. 추가 `recipientMapping`은 표시용이다. `routingVerified=false`인 배정 정보로 실제 영향권이나 푸시 수신자를 확정하지 않는다.
- 기존 `GET/PATCH /api/v1/members/me/ai-consent`를 사용한다. PATCH 본문 예시는 `{"consented":true}`이며 철회에는 `false`를 보낸다. `POST /api/v1/ai/guidance`는 서버가 반환한 `conversationId`가 있는 경우에만 다음 요청에 이를 전달할 수 있다.

## Android FCM 설정 및 검증 절차

1. Firebase 프로젝트에 운영 Android 패키지명으로 앱을 등록한다. Android 빌드에 해당 프로젝트의 `google-services.json`을 연결하고, 사용 중인 알림 SDK 설정을 적용해 네이티브 앱을 빌드한다. 앱에 Firebase 서버 서비스 계정 파일을 포함하지 않는다.
2. Android 알림 채널을 만든 다음 사용자 권한과 앱 수신 설정을 확인한다. 같은 Firebase 프로젝트의 **네이티브 FCM 등록 토큰**을 구한다. Expo 푸시 토큰이나 iOS의 APNs 토큰을 이 API에 그대로 보내지 않는다.
3. 인증된 요청으로 `PUT /api/v1/notification-devices/{deviceId}`에 `{"fcmToken":"<native FCM token>","platform":"ANDROID"}`를 보낸다. 설치별 식별자를 유지하고 토큰이 갱신되면 같은 경로에 PUT한다. 토큰은 로그에 남기지 않는다. 수신 해제 또는 로그아웃으로 세션이 폐기되기 전에 `DELETE /api/v1/notification-devices/{deviceId}`를 호출한다. 성공 응답은 HTTP 204다. 서버 수신 설정은 `GET/PATCH /api/v1/notification-settings`를 사용한다.
4. 백엔드 알림 저장·토큰 암호화 설정을 확인한다. 서버 FCM 송신을 검증할 때는 격리 환경에만 `EODIISSEO_FCM_ENABLED=true`와 읽기 전용 서비스 계정 파일 경로 `FCM_SERVICE_ACCOUNT_PATH`를 설정한다. 토큰 암호화 키 파일 경로는 `EODIISSEO_NOTIFICATION_TOKEN_KEY_PATH`로 지정한다. 앱과 서버의 Firebase 프로젝트가 일치해야 한다.
5. 등록·갱신·해지와 알림 권한 거부를 시험한 뒤, 승인된 시험용 기기로 포그라운드·백그라운드·앱 종료 상태에서의 수신 및 탭 이동을 확인한다. 기존 재난 사건 알림의 `data.disasterId`가 유효한 경우 기존 상세 화면으로 이동한다.

현재 백엔드에서 신규 공식 발표 알림은 보류 후보로만 저장된다. 실기기 발송, iOS·웹 푸시 및 공식 발표 알림 탭 이동은 별도 검증이 필요하다.
