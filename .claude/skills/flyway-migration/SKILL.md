---
name: flyway-migration
description: Flyway 마이그레이션 파일 생성 — 서비스별 디렉토리 선택, Entity 크로스체크, named FK, VARCHAR(20) enum, 암호화 컬럼 VARCHAR(512) 패턴 준수
---

# Flyway Migration 생성 스킬

## 1. 마이그레이션 위치·버전 번호 확인

마이그레이션은 **테이블을 소유한 서비스의 디렉토리**에 둔다 — 다른 서비스 소유 스키마의 테이블은 참조 금지(FK 포함):

| 소유 스키마 | 소유 서비스 | 마이그레이션 위치 | 이력 테이블 |
|---|---|---|---|
| `public` / `finance` / `kista_ref` | root(`:api`) | `src/main/resources/db/migration` | `flyway_schema_history_api` |
| `trading` / `trading_ref` | trading-core | `src/main/resources/db/migration-trading` | `flyway_schema_history_trading` |

테이블→스키마 소유 표는 `docs/agents/flyway.md` "DB 스키마 5분리" 참고. 새 테이블은 스키마 한정 이름(`trading.orders` 등)으로 만든다.

bash 명령으로 해당 서비스 디렉토리의 최신 버전 확인 후 +1:
  ls src/main/resources/db/migration/ | sort -V | tail -3                       # root
  ls src/main/resources/db/migration-trading/ | sort -V | tail -3  # trading
파일명: V{N+1}__<영문_설명>.sql

브랜치/워크트리 간 미머지 마이그레이션 파일이 있으면 버전 번호가 충돌할 수 있다 (병렬 브랜치가 같은 버전 번호의 서로 다른 파일을 만들어 실제 배포 롤백 2회 발생). 로컬 ls뿐 아니라 아래 명령으로 다른 브랜치의 최근 마이그레이션도 함께 확인할 것:
  git log --all --diff-filter=A -- 'src/main/resources/db/migration/*' 'src/main/resources/db/migration-trading/*'

root와 trading 마이그레이션은 `kista-web`·`kista-worker` 순차 배포 backward-compat(expand/contract)을 지켜야 한다 (→ `docs/agents/constraints.md` "영속성" 절, 상세는 `docs/agents/flyway.md`).

## 2. Entity ↔ SQL 크로스체크 (필수)

- Entity @Column의 nullable/length/precision/scale 값이 SQL 컬럼 정의와 일치하는지 확인
- ddl-auto: validate 는 컬럼 누락과 타입 종류 불일치만 부팅 시 SchemaManagementException으로 잡는다
- length/precision/scale·NOT NULL 불일치는 통과하므로 직접 대조한다 (NOT NULL은 null 삽입 시 DataIntegrityViolationException)

## 3. 필수 규칙

ENUM 컬럼: PostgreSQL 네이티브 ENUM(CREATE TYPE) 금지 → VARCHAR(20) 사용

암호화 컬럼: AES-256 저장 컬럼은 VARCHAR(512) 이상
  대상: account_no, app_key, secret_key, telegram_bot_token

FK 선언: 반드시 명시적 이름 사용
  CONSTRAINT <table>_<col>_fkey FOREIGN KEY (...) REFERENCES ... ON DELETE <CASCADE|RESTRICT>
  인라인 REFERENCES 사용 시 테이블 재생성 패턴에서 제약명 충돌(_fkey1 자동 부여)

컬럼 타입 변경: USING 캐스팅 필수
  ALTER TABLE t ALTER COLUMN c TYPE VARCHAR(20) USING c::text

컬럼 순서: CREATE TABLE 컬럼 순서 = Entity 필드 선언 순서
  모든 테이블 공통 순서: pk, fk, 비즈니스 컬럼…, created_at, updated_at, deleted_at
  (감사·삭제 컬럼은 반드시 이 순서로 맨 뒤, 없는 컬럼은 생략)

## 4. 테이블 재생성 패턴 (컬럼 순서 변경 필요 시)

  ALTER TABLE xxx RENAME TO xxx_old;
  -- named UNIQUE 제약은 RENAME 직후·CREATE 전에 제거
  ALTER TABLE xxx_old DROP CONSTRAINT IF EXISTS uq_xxx;
  -- PK 인덱스명은 스키마 전역이고 테이블 RENAME을 따라가지 않는다 — 새 테이블 생성 전 리네임, named 인덱스는 DROP
  ALTER INDEX xxx_pkey RENAME TO xxx_old_pkey;
  DROP INDEX idx_xxx_...;
  CREATE TABLE xxx (...);
  INSERT INTO xxx SELECT ... FROM xxx_old;
  DROP TABLE xxx_old;
  -- 인덱스·타 테이블에서 참조하던 FK 재생성 (과거 예시 파일은 baseline 스쿼시로 사라짐)

실제 제약명 확인: SELECT conname FROM pg_constraint WHERE conrelid = '<table>'::regclass AND contype = 'f';
실제 PK 인덱스명 확인: SELECT indexname FROM pg_indexes WHERE schemaname = '<schema>' AND tablename = '<table>';
PK 인덱스명이 `<table>_pkey`가 아닐 수 있다 — 없는 이름으로 ALTER INDEX를 쓰면 "relation does not exist"로 배포가 실패한다. 운영 DB에서 실제 이름을 확인해 그 이름으로 쓴다. 리네임을 빼면 새 PK 인덱스가 `<table>_pkey1`로 생긴다

## 5. 검증

./gradlew compileJava — BOM 없는지, Entity 필드 타입 컴파일 오류 없는지 확인
