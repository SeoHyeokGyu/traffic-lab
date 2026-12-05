#!/bin/sh
# 시나리오마다 스키마 하나와 그 스키마만 쓰는 계정을 만든다(결정 기록 004).
# 데이터 디렉터리가 비어 있을 때 한 번만 실행된다. 테이블은 각 서비스의 Flyway 가 만든다(결정 기록 016).
set -eu

create_scenario_schema() {
  name="$1"
  password="$2"
  psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
    -v name="$name" -v password="$password" <<'SQL'
CREATE ROLE :"name" LOGIN PASSWORD :'password';
CREATE SCHEMA :"name" AUTHORIZATION :"name";
ALTER ROLE :"name" SET search_path = :"name";
SQL
}

psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" <<'SQL'
REVOKE ALL ON SCHEMA public FROM PUBLIC;
REVOKE CREATE ON DATABASE target FROM PUBLIC;
SQL

create_scenario_schema ticketing "$TICKETING_DB_PASSWORD"
create_scenario_schema subscription "$SUBSCRIPTION_DB_PASSWORD"
create_scenario_schema delivery "$DELIVERY_DB_PASSWORD"
