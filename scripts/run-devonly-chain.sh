#!/bin/sh
# DEV_ONLY 手动入口。只把白名单配置交给已有的 DevOnlyChainMain，不启动 WorkerApplication。
set -eu

ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
PLACEMENT=company
ENV_LABEL=.env
ENV_FILE=$ROOT/.env
if [ "${1:-}" = "local" ]; then
    PLACEMENT=local
    ENV_LABEL=.env.local
    ENV_FILE=$ROOT/.env.local
    shift
fi
MAIN_CLASS=com.mtx.rdp.worker.devonly.DevOnlyChainMain

usage() {
    echo "用法: scripts/run-devonly-chain.sh [local] [rerun-failed testTaskId]" >&2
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

reject_env_file() {
    echo "$1" >&2
    exit 1
}

assert_private_env_file() {
    file=$1
    if [ -L "$file" ]; then
        reject_env_file "$ENV_LABEL 不能是符号链接，拒绝加载"
    fi
    case "$(uname -s)" in
        Darwin)
            bits=$(stat -f '%Lp' "$file")
            ;;
        Linux)
            bits=$(stat -c '%a' "$file")
            ;;
        *)
            reject_env_file "$ENV_LABEL 权限检查不支持当前系统，拒绝加载"
            ;;
    esac
    case "$bits" in
        600|0600) ;;
        *)
            reject_env_file "$ENV_LABEL 必须仅所有者可读写，拒绝加载"
            ;;
    esac
    case "$(uname -s)" in
        Darwin)
            acl_count=$(ls -le "$file" | wc -l | tr -d ' ')
            if [ "$acl_count" -gt 1 ]; then
                reject_env_file "$ENV_LABEL 带有 ACL，拒绝加载"
            fi
            ;;
        Linux)
            if command -v getfacl >/dev/null 2>&1; then
                if getfacl -cp "$file" | grep -E '^(user|group):[^:]|mask::' >/dev/null 2>&1; then
                    reject_env_file "$ENV_LABEL 带有 ACL，拒绝加载"
                fi
            else
                flag=$(ls -ld "$file")
                flag=${flag%% *}
                case "$flag" in
                    *+)
                        reject_env_file "$ENV_LABEL 带有 ACL，拒绝加载"
                        ;;
                esac
            fi
            ;;
    esac
}

load_env_file() {
    file=$1
    if [ ! -e "$file" ]; then
        return 0
    fi
    assert_private_env_file "$file"
    if [ ! -f "$file" ]; then
        reject_env_file "$ENV_LABEL 必须是普通文件，拒绝加载"
    fi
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
        if [ "$PLACEMENT" = "local" ] && [ "$host" != "127.0.0.1" ]; then
            echo "local 的 Doris BE 只能使用 127.0.0.1" >&2
            exit 1
        fi
        count=$((count + 1))
    done
    if [ "$count" -lt 1 ]; then
        echo "Doris BE 地址无效" >&2
        exit 1
    fi
}

if [ "$PLACEMENT" = "local" ] && [ ! -e "$ENV_FILE" ]; then
    echo "缺少 .env.local，拒绝读取 .env" >&2
    exit 1
fi
load_env_file "$ENV_FILE"

require_loopback() {
    name=$1
    value=$2
    if [ "$PLACEMENT" != "local" ]; then
        return 0
    fi
    rest=$value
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
            *:*)
                host=${token%:*}
                ;;
            *)
                host=$token
                ;;
        esac
        if [ "$host" != "127.0.0.1" ]; then
            echo "local 的 $name 只能使用 127.0.0.1" >&2
            exit 1
        fi
    done
}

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
require_loopback "MySQL" "${MTX_RDP_DEV_MYSQL_HOST:-}"
require_loopback "Kafka" "${MTX_RDP_DEV_KAFKA_BOOTSTRAP:-}"
require_loopback "Doris FE" "${MTX_RDP_DEV_DORIS_HOST:-}"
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

rerun_task=
if [ "$#" -eq 2 ]; then
    rerun_task=$2
fi

cd "$ROOT"
if [ "$PLACEMENT" = "local" ]; then
    export MTX_RDP_DEV_PLACEMENT=LOCAL
else
    unset MTX_RDP_DEV_PLACEMENT
fi
echo "DEV_ONLY 手动入口"
if [ "$PLACEMENT" = "local" ]; then
    echo "环境: LOCAL"
    echo "配置文件: .env.local"
    echo "MySQL: ${MTX_RDP_DEV_MYSQL_HOST}:${MTX_RDP_DEV_MYSQL_PORT}"
    echo "Kafka: ${MTX_RDP_DEV_KAFKA_BOOTSTRAP}"
    echo "Doris FE: ${MTX_RDP_DEV_DORIS_HOST}"
    echo "Doris BE: ${MTX_RDP_DEV_DORIS_BE}"
else
    echo "环境: COMPANY"
    echo "配置文件: .env"
fi
echo "主类: $MAIN_CLASS"
echo "不启动 WorkerApplication"

./mvnw -pl app-worker -am -DskipTests install
classpath_file=$(mktemp "${TMPDIR:-/tmp}/dev-only-classpath.XXXXXX")
./mvnw -pl app-worker -DincludeScope=runtime dependency:build-classpath "-Dmdep.outputFile=$classpath_file"
classpath=$(cat "$classpath_file")
rm -f "$classpath_file"
if [ -z "$classpath" ]; then
    echo "无法解析 app-worker 运行时类路径" >&2
    exit 1
fi

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    java_bin=$JAVA_HOME/bin/java
else
    java_bin=java
fi

if [ -n "$rerun_task" ]; then
    exec "$java_bin" -cp "app-worker/target/classes:$classpath" "$MAIN_CLASS" rerun-failed "$rerun_task"
fi
exec "$java_bin" -cp "app-worker/target/classes:$classpath" "$MAIN_CLASS"
