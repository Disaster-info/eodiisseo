# 백엔드 배포 및 복귀 절차

## 사전 확인

1. 운영 Compose 프로젝트 디렉터리에서 `docker compose config --services`와 `docker compose ps`로 DB·백엔드·GPU 터널 서비스의 실제 이름과 상태를 확인한다. 아래 명령은 서비스 이름이 `db`, `backend`, `gpu-tunnel`인 경우다. 렌더링된 전체 환경 설정을 출력하지 않는다.
2. 현재 백엔드 이미지 태그 또는 다이제스트와 환경 설정을 별도 보관한다. DB 접속 변수가 이미 전달되는 운영 DB 컨테이너에서 `umask 077` 후 `docker compose exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > pre-release.dump`를 실행한다. 같은 PostgreSQL 버전의 `pg_restore --list pre-release.dump`로 파일을 검사한다.
3. 이전 설정을 유지한다. `COLLECTION_ANNOUNCEMENT_ALERT_INTAKE_ENABLED=false` 및 `EODIISSEO_FCM_ENABLED=false`를 확인한다. RAG 승인·임베딩·검색 설정, 산불 위험예보 수집 지역, 모델과 운영 인증 설정은 기존 값을 사용한다.

## 설정

| 설정 | 기본값 및 적용 |
|---|---|
| `SAFETYDATA_NATURAL_GUIDANCE_KEY` | 기존 운영 환경에서 주입. 키를 읽거나 출력하지 않고 Worker에 전달 |
| `EODIISSEO_GUIDANCE_COLLECTION_ENABLED` | 기존 기본값 유지. Worker를 켜도 신규 소스 행은 기본 비활성 |
| `EODIISSEO_GUIDANCE_MOIS_DAILY_LIMIT` | 기본값 10으로 변경. 계정 한도 확인 후 명시하고 3개 카테고리의 합계로 집계 |
| `COLLECTION_SHELTER_SNAPSHOT_SYNC_ENABLED` | 기본값 false. 검증된 전체 응답에서만 동일 공급처의 누락 시설을 가린다. 빈 결과와 직전 양수 성공 수량 또는 현재 활성 수량 대비 5% 초과 감소는 검토 대상으로 보류 |
| `WEATHER_QUOTA_SCOPE` | 기본은 빈 문자열로 기존 동작 유지. 같은 계정 범위는 `KMA`, 별도 계정은 `KMA_WEATHER` |
| `COLLECTION_KMA_WEATHER_DAILY_LIMIT` | 별도 날씨 원장의 명시 한도. 기본값 0. 공용 범위에서는 기존 `COLLECTION_KMA_DAILY_LIMIT` 사용 |

국민행동요령 스냅샷과 원본 페이지는 카테고리별로 저장하며, 정규화 행은 `RIGHTS_REVIEW_PENDING`이다. 본문이 비어 있으면 null로 저장한다. 표시 또는 가공 허가와 내용 검토를 별도로 완료한 후 기존 승인 절차를 사용한다. 스냅샷 자체로 RAG 자격을 부여하지 않는다.

공급처 할당량을 확인한 후 DB 담당자가 다음 범위만 활성화한다. HTTP 실호출 검증은 홍수 1페이지, 호우 1페이지, 지진 2페이지를 포함한다.

```sql
update guidance_collection_source set enabled=true,next_attempt_at=now()
where source_key in ('MOIS_NATURAL_GUIDANCE_API_01002',
                     'MOIS_NATURAL_GUIDANCE_API_01003',
                     'MOIS_NATURAL_GUIDANCE_API_01011');
select source_key,last_status,last_error,last_success_at,body_sha256
from guidance_collection_source where source_key like 'MOIS_NATURAL_GUIDANCE_API%';
select source_key,korea_day,calls from guidance_api_daily_usage
where source_key='MOIS_NATURAL_GUIDANCE_API' order by korea_day desc limit 7;
```

## 배포 및 GPU 터널

Compose에서 새 백엔드 이미지 태그를 지정한다. 터널이 `network_mode: service:backend`로 연결된 경우 백엔드 교체 전에 터널을 정지하고 새 네임스페이스가 생성된 뒤 별도 재생성한다.

```sh
docker compose stop gpu-tunnel
docker compose up -d --no-deps --force-recreate backend
docker compose up -d --no-deps --force-recreate gpu-tunnel
docker compose ps backend gpu-tunnel
docker compose logs --tail=80 gpu-tunnel
```

터널 SSH 설정의 `ExitOnForwardFailure=yes`, `ServerAliveInterval=30`, `ServerAliveCountMax=3`와 Compose 재시작 정책을 검토한다. Compose 재시작 정책은 네임스페이스 교체 자체를 해결하지 않으므로 터널 재생성 순서를 유지한다. 백엔드 네임스페이스에서 로컬 Ollama 프록시의 `/api/tags`를 점검한다. 컨테이너에 HTTP 클라이언트가 없으면 해당 네임스페이스에 접속할 수 있는 검증용 환경을 사용한다. DB·웹 서비스는 재생성 대상에서 제외한다.

## 검증 및 복귀

- 운영 DB에서 `select version,checksum,success from flyway_schema_history order by installed_rank;`로 신규 버전 `2026120201`, `2026120202` 및 기존 이력을 확인한다.
- 승인된 세션으로 `GET /api/v1/dashboard`, `GET /api/v1/disasters/official-notices?source=KMA_WARNING`, `GET /api/v1/disasters/disaster-messages`, `GET /api/v1/disasters/wildfire-risk?regionCode=41150`, `GET /api/v1/weather/current?latitude=37.5665&longitude=126.9780`, `GET /api/v1/members/me/ai-consent`를 확인한다. 발표를 읽을 수 있어도 사건 목록에 별도 검증 근거가 필요하다.
- 복귀할 때는 신규 카테고리 행을 먼저 비활성화한다. 구버전에서 기본 카테고리 호출이 실행되지 않도록 `MOIS_NATURAL_GUIDANCE_API` 원본 소스도 비활성인지 확인한다.
- 신규 JAR의 `BOOT-INF/classes/db/owned-runtime/V2026120201__mois_guidance_categories.sql`, `BOOT-INF/classes/db/migration/V2026120202__wildfire_region_receipt.sql`을 원본 바이트로 추출한다. 복귀할 JAR에 이미 포함된 버전은 제외한다. 복귀 대상에 없는 다른 적용 SQL도 같은 방식으로 추출한다.
- 폴더를 읽기 전용으로 마운트하고 복귀 컨테이너에 `SPRING_FLYWAY_LOCATIONS=classpath:db/migration,classpath:db/owned-runtime,classpath:db/rag-vector,filesystem:/opt/eodiisseo/flyway-rollback`을 설정한다. 이전 이미지로 전환하고 위의 백엔드·터널 재생성 순서를 반복한다. SQL과 Flyway 이력을 보존한다. `repair`, `clean`, 이력 삭제는 사용하지 않는다.
- 신규 JAR로 돌아올 때는 그 JAR에 포함된 버전과 중복되는 외부 SQL 위치를 제거한다.
