# OpenStack 배포 안내

이 폴더는 **웹 버전 + 백엔드**를 OpenStack 가상 서버(VM) 한 대에서 Docker 로 운영하기 위한 설정입니다.
모바일 앱(iOS·Android)은 서버에 올리지 않고 스토어로 배포하며, 서버 주소만 이 서버를 가리키게 합니다.

## 전체 구조

```
                         OpenStack VM (Ubuntu + Docker)
사용자 브라우저 ──┐       ┌────────────────────────────────────────────┐
                 ├─ 80 ─▶│ web (nginx)                                  │
모바일 앱 ───────┘       │  ├ /            → 웹 화면 파일 (index.html·JS) │
                         │  └ /api/...     → backend:8080 으로 전달 ──┐  │
                         │ backend (별도 저장소의 이미지) ◀───────────┘  │
                         └────────────────────────────────────────────┘
```

- 바깥으로 열리는 문은 **web 의 80 포트 하나**뿐입니다. 백엔드는 web 을 거쳐서만 접근합니다.
- 웹 화면과 API 가 같은 주소를 쓰므로 CORS(다른 주소 간 요청 허용) 설정이 필요 없습니다.

| 파일 | 하는 일 |
|---|---|
| `../Dockerfile` | 웹 버전을 빌드(`npm run build:web`)하고 nginx 이미지에 담음 |
| `../.dockerignore` | 빌드에 보내지 않을 파일 (`node_modules`, 로컬 키 `.env.local` 등) |
| `nginx.conf` | 화면 파일 제공, `/api/` 를 백엔드로 전달, 캐시 설정 |
| `security-headers.conf` | 모든 응답에 붙는 보안 헤더 (HTTPS 를 켜면 맨 아래 HSTS 줄의 `#` 을 지우기) |
| `compose.yaml` | web·backend 컨테이너를 한 번에 실행하는 설정 |
| `.env.example` | 서버에서 채울 값의 예시 (→ `.env` 로 복사) |
| `cloud-init.yaml` | VM 을 처음 만들 때 Docker 를 자동 설치하는 스크립트 |

## 1. OpenStack 에서 서버 만들기 (Horizon 대시보드 기준)

1. **키 페어**: `프로젝트 > 컴퓨트 > 키 페어` 에서 생성 → 내려받은 `.pem` 파일을 잘 보관 (SSH 접속 열쇠)
2. **보안 그룹**: `네트워크 > 보안 그룹` 에서 새 그룹을 만들고 규칙 추가
   | 방향 | 포트 | 원격(허용 대상) | 용도 |
   |---|---|---|---|
   | 수신 | 22 (SSH) | **내 IP/32** 만 | 서버 접속. 전체 공개(0.0.0.0/0) 하지 않기 |
   | 수신 | 80 (HTTP) | 0.0.0.0/0 | 웹·API |
   | 수신 | 443 (HTTPS) | 0.0.0.0/0 | 나중에 HTTPS 를 켤 때 |
3. **인스턴스 시작**: `컴퓨트 > 인스턴스 > 인스턴스 시작`
   - 이미지: Ubuntu 22.04 또는 24.04
   - Flavor: **vCPU 2개 / 메모리 4GB 이상** 권장 (웹 빌드할 때 메모리를 많이 씀. 2GB 면 빌드가 멈출 수 있음)
   - 키 페어·보안 그룹: 위에서 만든 것 선택
   - 구성(Configuration) > 사용자 정의 스크립트: `cloud-init.yaml` 내용을 그대로 붙여 넣기 → 부팅하면서 Docker 자동 설치
4. **유동 IP(Floating IP)**: 인스턴스 오른쪽 메뉴 `유동 IP 연결` → 외부에서 접속할 공인 주소가 생김 (이하 `<서버IP>`)

## 2. 서버에 접속해 실행하기

```bash
# 내 컴퓨터에서
chmod 400 내키.pem
ssh -i 내키.pem ubuntu@<서버IP>

# 서버에서 — Docker 설치가 끝났는지 확인 (cloud-init 은 부팅 후 몇 분 걸림)
docker --version && docker compose version

# 코드 받기 (비공개 저장소면 GitHub 토큰이나 Deploy key 필요)
git clone <저장소 주소> eodiisseo
cd eodiisseo/apps/mobile/deploy   # 이 문서의 deploy/ 는 모두 이 폴더

# 설정값 작성
cp .env.example .env
nano .env        # TMAP 키 등 입력 후 Ctrl+O, Enter, Ctrl+X

# 빌드 + 실행 (처음엔 몇 분 걸림)
docker compose up -d --build
```

브라우저에서 `http://<서버IP>` 로 접속하면 로그인 화면이 보입니다.

## 3. 자주 쓰는 명령

| 하고 싶은 것 | 명령 (`deploy` 폴더에서) |
|---|---|
| 상태 보기 | `docker compose ps` |
| 로그 보기 | `docker compose logs -f web` (백엔드는 `backend`) |
| 새 버전 배포 | `git pull && docker compose up -d --build` |
| 멈추기 | `docker compose down` |
| 오래된 이미지 정리 | `docker image prune -f` |

`.env` 의 `EXPO_PUBLIC_*` 값을 바꿨다면 **반드시 `--build`** 로 다시 빌드해야 반영됩니다. 이 값들은 빌드할 때 화면 코드에 박히기 때문입니다.

## 4. 백엔드 붙이기

백엔드는 같은 저장소의 `backend/Dockerfile` 로 이미지를 만듭니다. (미리 빌드해 레지스트리에 올린 이미지를 써도 됨)

1. 서버의 `deploy/.env` 에서 `COMPOSE_PROFILES=backend` 줄의 `#` 을 지우고, 둘 중 하나를 고릅니다.
   - **서버에서 소스로 빌드**: `COMPOSE_FILE=compose.yaml:compose.backend-build.yaml` 줄의 `#` 을 지움 (`BACKEND_IMAGE` 는 비워 둠)
   - **레지스트리 이미지 실행**: `BACKEND_IMAGE=ghcr.io/팀이름/eodiisseo-backend:1.0.0` 을 넣음. 이때는 `compose.backend-build.yaml` 을 쓰지 않으므로
     `--build` 를 붙여도 웹만 다시 빌드되고 백엔드는 지정한 이미지 그대로 실행됨 (`docker compose pull backend` 로 새 이미지 받기)
2. 백엔드 비밀값은 `deploy/backend.env` 파일에 `이름=값` 형식으로 작성합니다. (git 에 올라가지 않음) 항목은 저장소 루트 `.env.example` 참고. 최소:
   ```
   DB_URL=jdbc:postgresql://<DB주소>:5432/<DB이름>
   DB_USERNAME=...
   DB_PASSWORD=...
   JWT_SECRET=<32바이트 이상 임의 문자열: openssl rand -base64 48>
   CORS_ALLOWED_ORIGIN_PATTERNS=https://<웹 주소>
   SPRING_FLYWAY_LOCATIONS=classpath:db/migration,classpath:db/owned-runtime
   # 앱 기능(재난·알림 설정·AI·그룹 위치 등) API 를 여는 스위치. 없으면 해당 API 가 꺼진 채로 뜸
   AUTH_BRIDGES_ENABLED=true
   EODIISSEO_OWNED_HTTP_ENABLED=true
   EODIISSEO_OWNED_RUNTIME_ENABLED=true
   EODIISSEO_NOTIFICATION_PERSISTENCE_ENABLED=true
   EODIISSEO_NOTIFICATION_AUTH_ENABLED=true
   EODIISSEO_NOTIFICATION_CRYPTO_ENABLED=true
   EODIISSEO_NOTIFICATION_TOKEN_KEY_PATH=/run/secrets/notification-token.key
   ```
3. 비밀 파일(알림 토큰 암호화 키, FCM 서비스 계정 JSON)은 `deploy/secrets/` 에 두면 컨테이너 안 `/run/secrets/` 로 읽기 전용 연결됩니다. (git 에 올라가지 않음)
   ```bash
   mkdir -p secrets && openssl rand -base64 32 > secrets/notification-token.key
   # 컨테이너는 root 가 아닌 사용자(uid 10001)로 실행 → 폴더는 들어갈 수 있게(755), 키 파일은 그 사용자만 읽게(400)
   sudo chmod 755 secrets
   sudo chown 10001 secrets/notification-token.key && sudo chmod 400 secrets/notification-token.key
   ```
   소유자를 바꾸지 않고 `chmod 600` 만 하면 Linux 서버에서 컨테이너가 키를 못 읽어 시작이 멈춥니다. 키 파일을 잃어버리면 저장된 푸시 토큰을 복호화할 수 없으니 안전한 곳에 따로 백업합니다.
4. `docker compose up -d --build`
5. 기존 DB 를 업그레이드한 경우 백엔드 README 의 "기존 DB 업그레이드" 단계(알림 기본 설정 채우기)를 한 번 실행합니다.

백엔드가 맞춰야 할 것:
- 컨테이너 안에서 **8080 포트**로 실행
- API 경로가 `/api/...` 로 시작 (nginx 가 경로를 바꾸지 않고 그대로 전달)

데이터베이스는 이 설정에 없습니다. 백엔드가 DB 를 쓰면 OpenStack 의 DB 서비스(Trove)를 쓰거나, `compose.yaml` 에 DB 컨테이너와 데이터 보관용 볼륨을 추가해야 합니다.

## 5. 도메인·HTTPS (도메인이 생기면 꼭 해야 하는 것)

지금은 `http://<서버IP>` 로 동작합니다. 시험 운영에는 충분하지만, 아래 기능은 **도메인 + HTTPS 없이는 동작하지 않습니다.**

| 기능 | 이유 |
|---|---|
| iOS·Android 앱의 서버 접속 | iOS 는 https 가 아닌 주소를 막고, Android 도 기본으로 막음 |
| 웹의 '현재 위치(GPS)' | 브라우저는 https 페이지에서만 위치 권한을 줌 (http 에서는 위치 직접 지정만 가능) |
| 웹 Google 로그인 | Google 은 IP 주소를 로그인 리다이렉트 주소로 등록할 수 없음 |

도메인이 생기면 할 일:
1. 도메인 DNS 에 **A 레코드** 추가: `도메인 → <서버IP>`
2. HTTPS 인증서 발급(Let's Encrypt, 무료)과 nginx 443 설정 — 도메인이 정해지면 이 저장소에 설정을 추가
3. Google Cloud Console·카카오 디벨로퍼스에 `https://도메인` 을 리다이렉트 주소로 등록
4. TMAP 앱 키에 도메인 제한을 걸었다면 새 도메인 추가

## 6. 모바일 앱이 이 서버를 쓰게 하기

모바일 앱은 상대 주소(`/api`)를 쓸 수 없어 **전체 주소**가 필요합니다. EAS 클라우드 빌드의 환경변수로 넣습니다.

```bash
npx eas-cli@latest env:create --environment production --name EXPO_PUBLIC_API_URL --value https://도메인 --visibility plaintext
```

위 5번의 이유로, 스토어에 낼 앱은 `https://도메인` 이 준비된 뒤에 빌드하세요.

## 7. Cloudflare Pages 로 웹 배포하기 (환경 설정)

웹만 Cloudflare Pages 에 올리고 백엔드는 따로 둘 때의 설정입니다. 웹과 API 주소가 달라지므로 CORS·쿠키 설정이 필요합니다.

**Cloudflare Pages 빌드 설정**

| 항목 | 값 |
|---|---|
| Root directory | `apps/mobile` (저장소 맨 위에는 `package.json` 이 없어 빌드 실패) |
| Build command | `npm run build:web` (API 주소 검사 → 웹 빌드 → 자산 경로 보정) |
| Build output directory | `dist` |
| Node 버전 | 22 (`apps/mobile/.node-version` 이 자동 적용) |

**웹 빌드 환경변수** (Production·Preview 각각. 빌드할 때 코드에 들어가므로 바꾸면 다시 빌드)

| 변수 | 필수 | 값 |
|---|---|---|
| `EXPO_PUBLIC_API_URL` | 필수 | `https://<백엔드 주소>`. 없으면 모든 API 가 방문자 PC 의 localhost:8080 으로 가서 실패 → `build:web` 이 빌드를 멈춤. http 원격 주소도 브라우저가 차단해 빌드를 멈춤 |
| `EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID` | 로그인 | Google OAuth 웹 클라이언트 ID |
| `EXPO_PUBLIC_KAKAO_REST_API_KEY` | 로그인 | 카카오 REST API 키 |
| `EXPO_PUBLIC_TMAP_MAP_KEY` | 지도 | TMAP 지도 SDK 전용 키 (콘솔에서 웹 주소로 도메인 제한). 예전 이름 `EXPO_PUBLIC_TMAP_APP_KEY` 도 대신 읽음 |

**백엔드 환경변수** (백엔드도 이 브랜치 버전으로 배포해야 함 — 웹 로그인이 쿠키 방식으로 바뀜)

| 변수 | 기본값 | 설정 |
|---|---|---|
| `CORS_ALLOWED_ORIGIN_PATTERNS` | localhost 만 | 실제 웹 주소 추가 (없으면 사전 확인 403 → API 전부 실패). 쿠키를 주고받으므로 `*` 금지 |
| `AUTH_COOKIE_SAME_SITE` | `Lax` | 웹과 백엔드가 다른 사이트(예: `*.pages.dev` 와 별도 도메인)면 `None` (HTTPS 필수). 같은 도메인 아래(`app.` / `api.`)면 그대로 |
| `AUTH_COOKIE_SECURE` | `true` | 로컬 http 개발에서만 `false` |
| `OAUTH_ALLOWED_REDIRECT_URIS` | localhost:8081 | 실제 웹 주소 추가 (Google·카카오 콘솔의 Redirect URI 와 같은 값) |
| `GOOGLE_CLIENT_ID`·`GOOGLE_WEB_CLIENT_ID`·`GOOGLE_CLIENT_SECRET` | 없음 | 웹 Google 로그인 (Secret 없으면 503) |
| `KAKAO_REST_API_KEY`·`KAKAO_CLIENT_SECRET`·`KAKAO_APP_ID` | 없음 | 웹 카카오 로그인 (`KAKAO_APP_ID` = 숫자 앱 ID) |
| `TMAP_APP_KEY` | 없음 | 경로 + 장소 검색·주소 변환(`/api/v1/places/*`) 서버 키. 앱 번들에 넣지 않음 |
| `AI_GUIDANCE_REQUESTS_PER_MINUTE` | `10` | AI 질문 회원당 분당 제한 |

**참고**: 웹 아이콘 폰트·뒤로 가기 이미지는 `assets/` 의 복사본을 쓰므로 빌드 명령과 관계없이 표시됩니다. Cloudflare 는 `node_modules` 폴더를 업로드하지 않아, 예전에는 아이콘이 깨졌습니다.

## 문제 해결

| 증상 | 확인할 것 |
|---|---|
| 접속이 안 됨 | 보안 그룹에 80 포트가 열렸는지, 유동 IP 가 연결됐는지, `docker compose ps` 에서 web 이 `running` 인지 |
| 빌드 중 멈추거나 `Killed` | 메모리 부족 → Flavor 를 4GB 이상으로 키우기 |
| 화면은 뜨는데 로그인·API 가 `502` | 백엔드가 없거나 꺼짐 → `docker compose logs backend` |
| `pull access denied for eodiisseo-backend` | 백엔드 실행 방식을 고르지 않음 → `.env` 에 `COMPOSE_FILE=compose.yaml:compose.backend-build.yaml`(소스 빌드) 또는 `BACKEND_IMAGE=…`(레지스트리) 중 하나 설정 (4장) |
| 새로고침하면 404 | `nginx.conf` 의 `try_files … /index.html` 이 빠졌는지 확인 |
| `.env` 값을 바꿨는데 그대로 | `--build` 를 붙여 다시 빌드했는지 |
