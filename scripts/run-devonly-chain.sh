#!/bin/sh
# DEV_ONLY 手动入口。只把白名单配置交给已有的 DevOnlyChainMain，不启动 WorkerApplication。
set -eu

ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
ENV_FILE=${RDP_DEVONLY_ENV_FILE:-$ROOT/.env}
MAIN_CLASS=com.mtx.rdp.worker.devonly.DevOnlyChainMain

usage() {
    echo "用法: scripts/run-devonly-chain.sh [rerun-failed testTaskId]" >&2
    exit 2
}

assign_if_unset() {
    key=$1
    value=$2
    case "$key" in
        MTX_RDP_DEV_KAFKA_BOOTSTRAP)
            if [ -z "${MTX_RDP_DEV_KAFKA_BOOTSTRAP+x}" ]; then
                MTX_RDP_DEV_KAFKA_BOOTSTRAP="$value"
                export MTX_RDP_DEV_KAFKA_BOOTSTRAP
            fi
            ;;
        MTX_RDP_DEV_MYSQL_HOST)
            if [ -z "${MTX_RDP_DEV_MYSQL_HOST+x}" ]; then
                MTX_RDP_DEV_MYSQL_HOST="$value"
                export MTX_RDP_DEV_MYSQL_HOST
            fi
            ;;
        MTX_RDP_DEV_MYSQL_PORT)
            if [ -z "${MTX_RDP_DEV_MYSQL_PORT+x}" ]; then
                MTX_RDP_DEV_MYSQL_PORT="$value"
                export MTX_RDP_DEV_MYSQL_PORT
            fi
            ;;
        MTX_RDP_DEV_MYSQL_DATABASE)
            if [ -z "${MTX_RDP_DEV_MYSQL_DATABASE+x}" ]; then
                MTX_RDP_DEV_MYSQL_DATABASE="$value"
                export MTX_RDP_DEV_MYSQL_DATABASE
            fi
            ;;
        MTX_RDP_DEV_MYSQL_USER)
            if [ -z "${MTX_RDP_DEV_MYSQL_USER+x}" ]; then
                MTX_RDP_DEV_MYSQL_USER="$value"
                export MTX_RDP_DEV_MYSQL_USER
            fi
            ;;
        MTX_RDP_DEV_MYSQL_PASSWORD)
            if [ -z "${MTX_RDP_DEV_MYSQL_PASSWORD+x}" ]; then
                MTX_RDP_DEV_MYSQL_PASSWORD="$value"
                export MTX_RDP_DEV_MYSQL_PASSWORD
            fi
            ;;
        MTX_RDP_DEV_DORIS_HOST)
            if [ -z "${MTX_RDP_DEV_DORIS_HOST+x}" ]; then
                MTX_RDP_DEV_DORIS_HOST="$value"
                export MTX_RDP_DEV_DORIS_HOST
            fi
            ;;
        MTX_RDP_DEV_DORIS_HTTP_PORT)
            if [ -z "${MTX_RDP_DEV_DORIS_HTTP_PORT+x}" ]; then
                MTX_RDP_DEV_DORIS_HTTP_PORT="$value"
                export MTX_RDP_DEV_DORIS_HTTP_PORT
            fi
            ;;
        MTX_RDP_DEV_DORIS_QUERY_PORT)
            if [ -z "${MTX_RDP_DEV_DORIS_QUERY_PORT+x}" ]; then
                MTX_RDP_DEV_DORIS_QUERY_PORT="$value"
                export MTX_RDP_DEV_DORIS_QUERY_PORT
            fi
            ;;
        MTX_RDP_DEV_DORIS_DATABASE)
            if [ -z "${MTX_RDP_DEV_DORIS_DATABASE+x}" ]; then
                MTX_RDP_DEV_DORIS_DATABASE="$value"
                export MTX_RDP_DEV_DORIS_DATABASE
            fi
            ;;
        MTX_RDP_DEV_DORIS_USER)
            if [ -z "${MTX_RDP_DEV_DORIS_USER+x}" ]; then
                MTX_RDP_DEV_DORIS_USER="$value"
                export MTX_RDP_DEV_DORIS_USER
            fi
            ;;
        MTX_RDP_DEV_DORIS_PASSWORD)
            if [ -z "${MTX_RDP_DEV_DORIS_PASSWORD+x}" ]; then
                MTX_RDP_DEV_DORIS_PASSWORD="$value"
                export MTX_RDP_DEV_DORIS_PASSWORD
            fi
            ;;
        MTX_RDP_DEV_DORIS_BE)
            if [ -z "${MTX_RDP_DEV_DORIS_BE+x}" ]; then
                MTX_RDP_DEV_DORIS_BE="$value"
                export MTX_RDP_DEV_DORIS_BE
            fi
            ;;
    esac
}

load_env_file() {
    file=$1
    if [ ! -f "$file" ]; then
        return 0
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
        line=$(printf '%s' "$line" | tr -d '\r')
        case "$line" in
            ''|\#*) continue ;;
        esac
        case "$line" in
            [A-Za-z_]*=*) ;;
            *) continue ;;
        esac
        key=${line%%=*}
        value=${line#*=}
        case "$key" in
            *[!A-Za-z0-9_]*) continue ;;
        esac
        assign_if_unset "$key" "$value"
    done < "$file"
}

require_value() {
    name=$1
    value=$2
    if [ -z "$value" ]; then
        echo "缺少环境变量: $name" >&2
        exit 1
    fi
}

require_port() {
    name=$1
    value=$2
    require_value "$name" "$value"
    case "$value" in
        ''|*[!0-9]*)
            echo "环境变量不是整数: $name" >&2
            exit 1
            ;;
    esac
    if [ "$value" -lt 1 ] || [ "$value" -gt 65535 ]; then
        echo "环境变量不是整数: $name" >&2
        exit 1
    fi
}

reject_root() {
    name=$1
    value=$2
    lowered=$(printf '%s' "$value" | tr '[:upper:]' '[:lower:]')
    if [ -z "$lowered" ] || [ "$lowered" = "root" ]; then
        echo "$name 不能使用 root" >&2
        exit 1
    fi
}

require_database() {
    name=$1
    value=$2
    if [ -n "$value" ] && [ "$value" != "mtx_rdp_dev_only" ]; then
        echo "$name 只允许 mtx_rdp_dev_only" >&2
        exit 1
    fi
}

trim_token() {
    token=$1
    while [ "${token# }" != "$token" ]; do
        token=${token# }
    done
    while [ "${token% }" != "$token" ]; do
        token=${token% }
    done
    printf '%s' "$token"
}

require_backends() {
    raw=$1
    require_value "MTX_RDP_DEV_DORIS_BE" "$raw"
    rest=$raw
    count=0
    while [ -n "$rest" ]; do
        case "$rest" in
            *,*)
                token=${rest%%,*}
                rest=${rest#*,}
                ;;
            *)
                token=$rest
                rest=
                ;;
        esac
        token=$(trim_token "$token")
        case "$token" in
            *:*) ;;
            *)
                echo "Doris BE 地址无效" >&2
                exit 1
                ;;
        esac
        host=${token%:*}
        port=${token##*:}
        case "$host" in
            ''|*/*|*@*|*:*)
                echo "Doris BE 地址无效" >&2
                exit 1
                ;;
        esac
        case "$host" in
            *\\*)
                echo "Doris BE 地址无效" >&2
                exit 1
                ;;
        esac
        case "$port" in
            ''|*[!0-9]*)
                echo "Doris BE 地址无效" >&2
                exit 1
                ;;
        esac
        if [ "$port" -lt 1 ] || [ "$port" -gt 65535 ]; then
            echo "Doris BE 地址无效" >&2
            exit 1
        fi
        count=$((count + 1))
    done
    if [ "$count" -lt 1 ]; then
        echo "Doris BE 地址无效" >&2
        exit 1
    fi
}

load_env_file "$ENV_FILE"

require_value "MTX_RDP_DEV_KAFKA_BOOTSTRAP" "${MTX_RDP_DEV_KAFKA_BOOTSTRAP:-}"
require_value "MTX_RDP_DEV_MYSQL_HOST" "${MTX_RDP_DEV_MYSQL_HOST:-}"
require_port "MTX_RDP_DEV_MYSQL_PORT" "${MTX_RDP_DEV_MYSQL_PORT:-}"
require_value "MTX_RDP_DEV_MYSQL_USER" "${MTX_RDP_DEV_MYSQL_USER:-}"
require_value "MTX_RDP_DEV_MYSQL_PASSWORD" "${MTX_RDP_DEV_MYSQL_PASSWORD:-}"
require_value "MTX_RDP_DEV_DORIS_HOST" "${MTX_RDP_DEV_DORIS_HOST:-}"
require_port "MTX_RDP_DEV_DORIS_HTTP_PORT" "${MTX_RDP_DEV_DORIS_HTTP_PORT:-}"
require_port "MTX_RDP_DEV_DORIS_QUERY_PORT" "${MTX_RDP_DEV_DORIS_QUERY_PORT:-}"
require_value "MTX_RDP_DEV_DORIS_USER" "${MTX_RDP_DEV_DORIS_USER:-}"
require_value "MTX_RDP_DEV_DORIS_PASSWORD" "${MTX_RDP_DEV_DORIS_PASSWORD:-}"
require_backends "${MTX_RDP_DEV_DORIS_BE:-}"
reject_root "MTX_RDP_DEV_MYSQL_USER" "${MTX_RDP_DEV_MYSQL_USER:-}"
reject_root "MTX_RDP_DEV_DORIS_USER" "${MTX_RDP_DEV_DORIS_USER:-}"
require_database "MTX_RDP_DEV_MYSQL_DATABASE" "${MTX_RDP_DEV_MYSQL_DATABASE:-}"
require_database "MTX_RDP_DEV_DORIS_DATABASE" "${MTX_RDP_DEV_DORIS_DATABASE:-}"

case $# in
    0) ;;
    2)
        if [ "$1" != "rerun-failed" ] || [ -z "$2" ]; then
            usage
        fi
        case "$2" in
            *[!A-Za-z0-9]*|'')
                echo "测试任务标识无效" >&2
                exit 2
                ;;
        esac
        if [ "${#2}" -gt 64 ]; then
            echo "测试任务标识无效" >&2
            exit 2
        fi
        ;;
    *)
        usage
        ;;
esac

cd "$ROOT"
echo "DEV_ONLY 手动入口"
echo "主类: $MAIN_CLASS"
echo "不启动 WorkerApplication"

if [ "$#" -eq 0 ]; then
    set -- -pl app-worker -am spring-boot:run "-Dspring-boot.run.main-class=$MAIN_CLASS"
else
    set -- -pl app-worker -am spring-boot:run "-Dspring-boot.run.main-class=$MAIN_CLASS" \
        "-Dspring-boot.run.arguments=rerun-failed $2"
fi

if [ -n "${RDP_DEVONLY_LAUNCHER:-}" ]; then
    exec "$RDP_DEVONLY_LAUNCHER" ./mvnw "$@"
fi
exec ./mvnw "$@"
