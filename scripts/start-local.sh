#!/bin/sh
# 家庭 Local 启动。只读取 .env.local，不读取 .env，也不连接 Nacos。
set -eu

load_local_env() {
    file=$1
    if [ ! -e "$file" ]; then
        echo "缺少 .env.local，拒绝读取 .env" >&2
        exit 1
    fi
    if [ -L "$file" ]; then
        echo ".env.local 不能是符号链接，拒绝加载" >&2
        exit 1
    fi
    if [ ! -f "$file" ]; then
        echo ".env.local 必须是普通文件，拒绝加载" >&2
        exit 1
    fi
    case "$(uname -s)" in
        Darwin)
            bits=$(stat -f '%Lp' "$file")
            ;;
        Linux)
            bits=$(stat -c '%a' "$file")
            ;;
        *)
            echo ".env.local 权限检查不支持当前系统，拒绝加载" >&2
            exit 1
            ;;
    esac
    case "$bits" in
        600|0600) ;;
        *)
            echo ".env.local 必须仅所有者可读写，拒绝加载" >&2
            exit 1
            ;;
    esac
    unset MTX_RDP_DEV_MYSQL_USER
    unset MTX_RDP_DEV_MYSQL_PASSWORD
    unset MTX_RDP_DEV_DORIS_USER
    unset MTX_RDP_DEV_DORIS_PASSWORD
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            ''|\#*) continue ;;
        esac
        key=${line%%=*}
        value=${line#*=}
        case "$key" in
            MTX_RDP_DEV_MYSQL_USER|MTX_RDP_DEV_MYSQL_PASSWORD|MTX_RDP_DEV_DORIS_USER|MTX_RDP_DEV_DORIS_PASSWORD)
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

APP=${1:-}
case "$APP" in
    admin) MODULE=app-admin ;;
    worker) MODULE=app-worker ;;
    *)
        echo "用法: scripts/start-local.sh admin|worker" >&2
        exit 1
        ;;
esac

ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
cd "$ROOT"
load_local_env "$ROOT/.env.local"

require MTX_RDP_DEV_MYSQL_USER
require MTX_RDP_DEV_MYSQL_PASSWORD
require MTX_RDP_DEV_DORIS_USER
require MTX_RDP_DEV_DORIS_PASSWORD
reject_root MTX_RDP_DEV_MYSQL_USER
reject_root MTX_RDP_DEV_DORIS_USER

# 地址只来自 application-local.yml。调用方壳层里残留的公司主机和 BE 不进入本进程。
for inherited in \
    MTX_RDP_DEV_MYSQL_HOST \
    MTX_RDP_DEV_MYSQL_PORT \
    MTX_RDP_DEV_MYSQL_DATABASE \
    MTX_RDP_DEV_KAFKA_BOOTSTRAP \
    MTX_RDP_DEV_KAFKA_BOOTSTRAP_SERVERS \
    MTX_RDP_DEV_DORIS_HOST \
    MTX_RDP_DEV_DORIS_HTTP_PORT \
    MTX_RDP_DEV_DORIS_QUERY_PORT \
    MTX_RDP_DEV_DORIS_DATABASE \
    MTX_RDP_DEV_DORIS_BE \
    MTX_RDP_DEV_DORIS_FE_SQL_HOST \
    MTX_RDP_DEV_DORIS_FE_SQL_PORT \
    MTX_RDP_DEV_DORIS_FE_HTTP_HOST \
    MTX_RDP_DEV_DORIS_FE_HTTP_PORT \
    MTX_RDP_DEV_DORIS_BE_ALLOWLIST \
    MTX_RDP_DORIS_FE_HOST \
    MTX_RDP_DORIS_BE_ALLOWLIST \
    MTX_RDP_ODS_MYSQL_HOST \
    MTX_RDP_ODS_DORIS_FE_HOST \
    MTX_RDP_ODS_DORIS_BE_ALLOWLIST \
    MTX_RDP_ODS_KAFKA_BOOTSTRAP_SERVERS \
    MTX_RDP_KAFKA_BOOTSTRAP_SERVERS
do
    unset "$inherited"
done

echo "开发环境: LOCAL"
echo "应用: $APP"
echo "配置来源: .env.local"
echo "服务地址: 127.0.0.1"
echo "本地配置回退: 已启用"
echo "Nacos: 不连接"
echo "敏感变量已设置，不显示取值"
echo "不执行 DDL，不清理数据"

export SPRING_PROFILES_ACTIVE=local
export MTX_RDP_CONFIG_LOCAL_FALLBACK=true
exec ./mvnw -pl "$MODULE" spring-boot:run
