#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# 在 QE 资源组创建 FC 3.0 函数，并在同一条命令里绑定 SLS 日志
#
# 背景（务必理解，否则会反复踩坑）：
#   FC 控制台/自动配置创建日志时会去建 Project，且不带资源组 → 落到 default
#   资源组(rg-acfmvtdvnrrgsxy)。而 QE 组的日志权限只授在 rg-aek6b2takltxscq
#   这个资源组维度，匹配不上，于是报：
#       Unauthorized: denied by sts or ram, action: log:CreateProject
#   本脚本的做法：Project 显式建到 QE 资源组，日志绑定走 FC 权限，
#   全程不碰 default 资源组，因此不需要 default 组的任何授权。
#
# 用法:
#   ./create-fc-with-log.sh <函数名> <代码.zip> <handler> [runtime] [内存MB] [cpu]
#   ./create-fc-with-log.sh --manifest functions.tsv
#
# 示例:
#   ./create-fc-with-log.sh gui_gu3 ./gui_gu3.zip fanyi.handler
#   ./create-fc-with-log.sh gui_gu3 ./gui_gu3.zip fanyi.handler python3.10 512 0.5
# ---------------------------------------------------------------------------
set -euo pipefail

# ===== 固定参数（不要改，改了就会掉进 default 资源组的坑）=====
REGION="${FC_REGION:-us-west-1}"
ACCOUNT_ID="1030727231236447"
RESOURCE_GROUP_ID="rg-aek6b2takltxscq"      # QE / 软件测试部
SLS_PROJECT="${SLS_PROJECT:-serverless-qe-us-west-1}"
LOGSTORE="${LOGSTORE:-default-logs}"
TTL="${LOGSTORE_TTL:-30}"
SHARDS="${LOGSTORE_SHARDS:-2}"
INDEX_JSON='{"chn":false,"caseSensitive":false,"token":[","," ",";","=","(",")","[","]","{","}",":"]}'

log()  { printf '\033[36m▶ %s\033[0m\n' "$*"; }
ok()   { printf '\033[32m✔ %s\033[0m\n' "$*"; }
warn() { printf '\033[33m! %s\033[0m\n' "$*" >&2; }
die()  { printf '\033[31m✘ %s\033[0m\n' "$*" >&2; exit 1; }

usage() { sed -n '12,20p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }

# ---------------------------------------------------------------------------
# 0. 环境与身份预检
# ---------------------------------------------------------------------------
preflight() {
  command -v aliyun >/dev/null 2>&1 || \
    die "未找到 aliyun CLI。macOS: brew install aliyun-cli / 其他: curl -sL https://aliyuncli.alicdn.com/install.sh | bash"

  local acc
  acc=$(aliyun sts GetCallerIdentity --cli-query AccountId 2>/dev/null | tr -d '"' || true)
  [ -n "$acc" ] || die "CLI 未登录。请先执行：aliyun configure --mode OAuth（用 ex_dafu.wang 登录）"
  [ "$acc" = "$ACCOUNT_ID" ] || die "账号不符：期望 $ACCOUNT_ID，当前 $acc。请切到正确账号后再执行"
  log "身份校验通过（account=$ACCOUNT_ID, region=$REGION）"
}

# ---------------------------------------------------------------------------
# 1. 确保 SLS Project 存在，且落在 QE 资源组
# ---------------------------------------------------------------------------
ensure_project() {
  if aliyun sls get-project --project "$SLS_PROJECT" --region "$REGION" >/dev/null 2>&1; then
    ok "SLS Project 已存在：$SLS_PROJECT"
    return
  fi
  # 区分"不存在"和"没权限"——后者不能当不存在处理
  local err
  err=$(aliyun sls get-project --project "$SLS_PROJECT" --region "$REGION" 2>&1 || true)
  if printf '%s' "$err" | grep -qiE 'unauthorized|denied|forbidden'; then
    die "读取 Project 被拒（鉴权问题，非不存在）：$err"
  fi

  log "创建 SLS Project：$SLS_PROJECT（资源组 $RESOURCE_GROUP_ID）"
  aliyun sls create-project \
    --project-name "$SLS_PROJECT" \
    --description "FC function logs (QE resource group)" \
    --resource-group-id "$RESOURCE_GROUP_ID" \
    --region "$REGION" >/dev/null
  ok "Project 已创建，落在 QE 资源组"
}

# ---------------------------------------------------------------------------
# 2. 确保 LogStore 存在
# ---------------------------------------------------------------------------
ensure_logstore() {
  if aliyun sls get-log-store --project "$SLS_PROJECT" --logstore "$LOGSTORE" \
       --region "$REGION" >/dev/null 2>&1; then
    ok "LogStore 已存在：$LOGSTORE"
    return
  fi
  log "创建 LogStore：$LOGSTORE (ttl=${TTL}d, shards=$SHARDS)"
  aliyun sls create-log-store \
    --project "$SLS_PROJECT" \
    --logstore-name "$LOGSTORE" \
    --ttl "$TTL" --shard-count "$SHARDS" \
    --region "$REGION" >/dev/null
  ok "LogStore 已创建"
}

# ---------------------------------------------------------------------------
# 3. 确保全文本索引存在（不建索引，"实时日志"查询会失败）
# ---------------------------------------------------------------------------
ensure_index() {
  if aliyun sls get-index --project "$SLS_PROJECT" --logstore "$LOGSTORE" \
       --region "$REGION" >/dev/null 2>&1; then
    ok "索引已存在"
    return
  fi
  log "创建全文本索引"
  aliyun sls create-index \
    --project "$SLS_PROJECT" --logstore "$LOGSTORE" \
    --line "$INDEX_JSON" \
    --region "$REGION" >/dev/null
  ok "索引已创建"
}

# ---------------------------------------------------------------------------
# 4. 创建函数（带日志配置）
# ---------------------------------------------------------------------------
create_one() {
  local fn="$1" zip="$2" handler="$3" runtime="${4:-python3.10}" mem="${5:-512}" cpu="${6:-0.5}"

  [ -f "$zip" ] || die "代码包不存在：$zip"

  if aliyun fc get-function --function-name "$fn" --region "$REGION" >/dev/null 2>&1; then
    warn "函数 $fn 已存在，跳过创建。只补日志可执行："
    warn "  aliyun fc update-function --region $REGION --function-name $fn \\"
    warn "    --log-config project=$SLS_PROJECT logstore=$LOGSTORE enableRequestMetrics=true enableInstanceMetrics=true"
    return 0
  fi

  log "创建函数 $fn (runtime=$runtime, handler=$handler, ${mem}MB/${cpu}vCPU)"
  aliyun fc create-function \
    --region "$REGION" \
    --function-name "$fn" \
    --runtime "$runtime" \
    --handler "$handler" \
    --code zipFile="$zip" \
    --memory-size "$mem" \
    --cpu "$cpu" \
    --disk-size 512 \
    --timeout 3600 \
    --resource-group-id "$RESOURCE_GROUP_ID" \
    --log-config project="$SLS_PROJECT" logstore="$LOGSTORE" \
                 enableRequestMetrics=true enableInstanceMetrics=true \
    >/dev/null

  # 验收：资源组 + 日志绑定
  local rg proj ls_
  rg=$(aliyun fc get-function --function-name "$fn" --region "$REGION" --cli-query resourceGroupId | tr -d '"')
  proj=$(aliyun fc get-function --function-name "$fn" --region "$REGION" --cli-query logConfig.project | tr -d '"')
  ls_=$(aliyun fc get-function --function-name "$fn" --region "$REGION" --cli-query logConfig.logstore | tr -d '"')

  [ "$rg" = "$RESOURCE_GROUP_ID" ] || die "$fn 资源组异常：$rg（期望 $RESOURCE_GROUP_ID）"
  [ "$proj" = "$SLS_PROJECT" ]    || die "$fn 日志绑定异常：project=$proj"
  printf '\033[32m✔ %s 创建完成  rg=%s  project=%s  logstore=%s\033[0m\n' "$fn" "$rg" "$proj" "$ls_"
}

# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------
case "${1:-}" in
  ""|-h|--help) usage ;;
esac

preflight
ensure_project
ensure_logstore
ensure_index

case "${1:-}" in
  --manifest)
    manifest="${2:?缺少 manifest 文件路径}"
    [ -f "$manifest" ] || die "manifest 不存在：$manifest"
    lineno=0
    while IFS=$'\t' read -r fn zip handler runtime mem cpu _rest; do
      lineno=$((lineno+1))
      case "$fn" in ''|'#'*) continue ;; esac
      [ -n "$zip" ] && [ -n "$handler" ] || die "manifest 第 $lineno 行缺字段（需: 函数名<TAB>zip<TAB>handler）"
      create_one "$fn" "$zip" "$handler" "${runtime:-python3.10}" "${mem:-512}" "${cpu:-0.5}"
    done < "$manifest"
    ;;
  *)
    [ $# -ge 3 ] || usage
    create_one "$1" "$2" "$3" "${4:-python3.10}" "${5:-512}" "${6:-0.5}"
    ;;
esac

ok "全部完成"
