#!/bin/sh
set -eu

load_protected_env() {
    file=$1
    if [ ! -f "$file" ]; then
        echo "缺少 .env" >&2
        exit 1
    fi
    mode=$(ls -l "$file" | awk '{print $1}')
    mode=${mode%@}
    case "$mode" in
        -rw-------) ;;
        *)
            echo ".env 必须仅所有者可读写，拒绝加载" >&2
            exit 1
            ;;
    esac
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            ''|\#*) continue ;;
        esac
        key=${line%%=*}
        value=${line#*=}
        case "$key" in
            MTX_RDP_DEV_MYSQL_USER|MTX_RDP_DEV_MYSQL_PASSWORD|MTX_RDP_DEV_DORIS_USER|MTX_RDP_DEV_DORIS_PASSWORD|MTX_RDP_ODS_*)
                export "$key=$value"
                ;;
        esac
    done < "$file"
}

require() {
    eval "value=\${$1-}"
    if [ -z "$value" ]; then
        echo "缺少环境变量: $1" >&2
        exit 1
    fi
}

reject_root() {
    eval "value=\${$1-}"
    lowered=$(printf '%s' "$value" | tr '[:upper:]' '[:lower:]')
    if [ "$lowered" = "root" ]; then
        echo "$1 不能使用 root" >&2
        exit 1
    fi
}

ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
cd "$ROOT"
load_protected_env "$ROOT/.env"

require MTX_RDP_DEV_MYSQL_USER
require MTX_RDP_DEV_MYSQL_PASSWORD
require MTX_RDP_DEV_DORIS_USER
require MTX_RDP_DEV_DORIS_PASSWORD
require MTX_RDP_ODS_MYSQL_HOST
require MTX_RDP_ODS_MYSQL_PORT
require MTX_RDP_ODS_MYSQL_DATABASE
require MTX_RDP_ODS_MYSQL_TABLE
require MTX_RDP_ODS_MYSQL_USER
require MTX_RDP_ODS_MYSQL_PASSWORD
require MTX_RDP_ODS_DORIS_FE_HOST
require MTX_RDP_ODS_DORIS_FE_HTTP_PORT
require MTX_RDP_ODS_DORIS_BE_ALLOWLIST
require MTX_RDP_ODS_DORIS_DATABASE
require MTX_RDP_ODS_DORIS_INDEX_TABLE
require MTX_RDP_ODS_DORIS_USER
require MTX_RDP_ODS_DORIS_PASSWORD
reject_root MTX_RDP_DEV_MYSQL_USER
reject_root MTX_RDP_DEV_DORIS_USER
reject_root MTX_RDP_ODS_MYSQL_USER
reject_root MTX_RDP_ODS_DORIS_USER

export MTX_RDP_ODS_BOOTSTRAP=192.168.1.51:9092
export MTX_RDP_ODS_KAFKA_TOPIC=mtx.rdp.ods.raw-message.company-dev
export MTX_RDP_ODS_KAFKA_GROUP=mtx-rdp-ods-company-acceptance
export MTX_RDP_ODS_ONCE=once
export SPRING_PROFILES_ACTIVE=company
export MTX_RDP_CONFIG_LOCAL_FALLBACK=true

echo "ODS 单次验收: COMPANY"
echo "group=$MTX_RDP_ODS_KAFKA_GROUP"
echo "验收 Topic 按本次 runId 生成，不复用历史 Topic，也不删除 Topic"
echo "敏感变量已设置，不显示取值"

./mvnw -pl app-worker -am -DskipTests clean install
exec ./mvnw -pl app-worker -DskipTests spring-boot:run \
    -Dspring-boot.run.arguments="--mtx.rdp.ods.ingestion.enabled=true --mtx.rdp.ods.ingestion.configured-consumer=false --mtx.rdp.ods.ingestion.poll-timeout=30s"
