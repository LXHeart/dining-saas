#!/usr/bin/env bash
# A 档验收脚本：四步 API 链路 + 三项固定验收清单
#
# 用法：
#   ./scripts/verify.sh
#   BASE_URL=http://127.0.0.1:8090 ./scripts/verify.sh
#   DB_PASSWORD=xxx ./scripts/verify.sh        # 验收项③「写完查真值」需要连库
#
# 三项固定验收清单（每次验收都必须过）：
#   ① 不刷新页面看列表   ② 连点两次同一操作   ③ 写完查真值
#
# 铁律：preview 与 create 的 Idempotency-Key 必须同一值，create 必须带 quoteProof。
set -uo pipefail

BASE_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SEED_SQL="${SEED_SQL:-}"
if [ -z "$SEED_SQL" ]; then
  for cand in "$BASE_DIR/sql/02-seed-a-tier.sql" "$BASE_DIR/sql/01-seed-a-tier.sql"; do
    if [ -f "$cand" ]; then SEED_SQL="$cand"; break; fi
  done
fi
BASE_URL="${BASE_URL:-http://111.170.6.15:8090}"
APP_ID="${APP_ID:-}"
QR_TOKEN="${QR_TOKEN:-}"
DISH_ID="${DISH_ID:-}"
SHOP_ID="${SHOP_ID:-}"
TABLE_NO="${TABLE_NO:-}"
DB_NAME="${DB_NAME:-dining_saas}"
DB_USERNAME="${DB_USERNAME:-root}"
DB_PASSWORD="${DB_PASSWORD:-}"

# 载入服务器上的 env（验收项③「写完查真值」必须连库，否则只能 SKIP = 未验证）
CLI_DB_USER="${DB_USERNAME:-}"
CLI_DB_PASS="${DB_PASSWORD:-}"
if [ -f "$BASE_DIR/env/a-tier.env" ]; then
  set -a
  # shellcheck disable=SC1090
  . "$BASE_DIR/env/a-tier.env"
  set +a
  printf '已载入 env：%s（DB_USERNAME=%s）\n' "$BASE_DIR/env/a-tier.env" "${DB_USERNAME:-未设置}"
fi
DB_USERNAME="${CLI_DB_USER:-${DB_USERNAME:-root}}"
DB_PASSWORD="${CLI_DB_PASS:-${DB_PASSWORD:-}}"

PASS=0; FAIL=0; SKIP=0
ok() { PASS=$((PASS+1)); printf '  [PASS] %s\n' "$1"; }
ng() { FAIL=$((FAIL+1)); printf '  [FAIL] %s\n' "$1"; }
sk() { SKIP=$((SKIP+1)); printf '  [SKIP] %s\n' "$1"; }

meta() {
  [ -f "$SEED_SQL" ] || return 0
  grep -m1 -e "-- @a-tier $1=" "$SEED_SQL" 2>/dev/null | sed "s|^-- @a-tier $1=||"
}

jcode() { printf '%s' "$1" | grep -oE '"code":-?[0-9]+' | head -1 | sed 's/.*://'; }
# 剥掉信封里每次都变的 traceId / ts：它们每次请求都不同，不剥会把同一份数据
# 误判成「两次拉取结果不一致」（假红）。
strip_meta() {
  printf '%s' "$1" | sed -E 's/"traceId":"[^"]*",?//; s/"ts":[0-9]+,?//'
}

# `order` 是保留字，SQL 里必须加反引号（printf \140 = 反引号）
BT="$(printf '\140')"

# 查库取首行；DB 不可用或未配置时返回空串 —— 对应断言记「未验证」，不假装通过
dbq() {
  command -v mysql >/dev/null 2>&1 || return 0
  [ -n "${DB_PASSWORD:-}" ] || return 0
  MYSQL_PWD="$DB_PASSWORD" mysql -h "${DB_HOST:-127.0.0.1}" -u "$DB_USERNAME" -N -B -D "$DB_NAME" -e "$1" 2>/dev/null | head -1
}

# 同上但保留错误信息，失败时便于定位
dbq_err() {
  MYSQL_PWD="$DB_PASSWORD" mysql -h "${DB_HOST:-127.0.0.1}" -u "$DB_USERNAME" -N -B -D "$DB_NAME" -e "$1" 2>&1
}
jstr()  { printf '%s' "$1" | grep -oE "\"$2\":\"[^\"]*\"" | head -1 | sed "s|^\"$2\":\"||; s|\"$||"; }
jnum()  { printf '%s' "$1" | grep -oE "\"$2\":-?[0-9]+" | head -1 | sed 's/.*://'; }

APP_ID="${APP_ID:-$(meta appid)}"
QR_TOKEN="${QR_TOKEN:-$(meta qr_token)}"
DISH_ID="${DISH_ID:-$(meta dish_id)}"
SHOP_ID="${SHOP_ID:-$(meta shop_id)}"
TABLE_NO="${TABLE_NO:-$(meta table_no)}"

printf '=== A 档验收（后端 %s）===\n' "$BASE_URL"
printf 'appid=%s  shop=%s  dish=%s  qr_token=%s  桌号=%s\n' "$APP_ID" "$SHOP_ID" "$DISH_ID" "$QR_TOKEN" "$TABLE_NO"

if [ -z "$APP_ID" ] || [ -z "$QR_TOKEN" ] || [ -z "$DISH_ID" ]; then
  printf '缺少播种元数据：找不到 %s（把 SEED_SQL 指向 02-seed-a-tier.sql，或手工传 APP_ID/QR_TOKEN/DISH_ID）\n' "$SEED_SQL" >&2
  exit 2
fi

printf '\n=== 第 1 步：登录（stub 登录网关）===\n'
CODE="a-tier-$(date +%s)"
LOGIN_RESP="$(curl -sS --max-time 20 -X POST "$BASE_URL/mini/auth/login" -H "X-AppId: $APP_ID" -H "Content-Type: application/json" -d "{\"code\":\"$CODE\"}" 2>&1)"
LOGIN_CODE="$(jcode "$LOGIN_RESP")"
TOKEN="$(jstr "$LOGIN_RESP" token)"
if [ "$LOGIN_CODE" = "0" ] && [ -n "$TOKEN" ]; then
  ok "登录成功（token 长度 ${#TOKEN}，tokenType=customer）"
else
  ng "登录失败：$LOGIN_RESP"
  printf '链路中断，退出。\n'
  exit 1
fi

printf '\n=== 第 2 步：绑桌（开台会话）===\n'
BIND_RESP="$(curl -sS --max-time 20 -X POST "$BASE_URL/mini/table/bind" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d "{\"qrToken\":\"$QR_TOKEN\"}" 2>&1)"
BIND_CODE="$(jcode "$BIND_RESP")"
SESSION_NO="$(jstr "$BIND_RESP" sessionNo)"
if [ -z "$SESSION_NO" ]; then SESSION_NO="$(jstr "$BIND_RESP" session)"; fi
if [ "$BIND_CODE" = "0" ] && [ -n "$SESSION_NO" ]; then
  ok "绑桌成功，会话号 $SESSION_NO"
else
  ng "绑桌失败：$BIND_RESP"
  printf '链路中断，退出。\n'
  exit 1
fi

printf '\n=== 第 3 步：结算预览（带 Idempotency-Key）===\n'
IDEM_KEY="a-tier-$(date +%s)-$RANDOM"
ITEMS="[{\"dishId\":$DISH_ID,\"qty\":1}]"
PREVIEW_RESP="$(curl -sS --max-time 20 -X POST "$BASE_URL/mini/order/preview" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $IDEM_KEY" -H "Content-Type: application/json" -d "{\"sessionNo\":\"$SESSION_NO\",\"items\":$ITEMS}" 2>&1)"
PREVIEW_CODE="$(jcode "$PREVIEW_RESP")"
PROOF="$(jstr "$PREVIEW_RESP" proof)"
PAY_AMOUNT="$(jnum "$PREVIEW_RESP" payAmount)"
if [ "$PREVIEW_CODE" = "0" ] && [ -n "$PROOF" ]; then
  ok "预览成功，报价凭证长度 ${#PROOF}，应付（分）=$PAY_AMOUNT"
else
  ng "预览失败：$PREVIEW_RESP"
  printf '链路中断，退出。\n'
  exit 1
fi

printf '\n=== 第 4 步：下单（同一 Idempotency-Key + quoteProof）===\n'
CREATE_BODY="{\"sessionNo\":\"$SESSION_NO\",\"items\":$ITEMS,\"quoteProof\":\"$PROOF\"}"
CREATE_RESP="$(curl -sS --max-time 20 -X POST "$BASE_URL/mini/order/create" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $IDEM_KEY" -H "Content-Type: application/json" -d "$CREATE_BODY" 2>&1)"
CREATE_CODE="$(jcode "$CREATE_RESP")"
ORDER_NO="$(jstr "$CREATE_RESP" orderNo)"
if [ "$CREATE_CODE" = "0" ] && [ -n "$ORDER_NO" ]; then
  ok "下单成功，订单号 $ORDER_NO"
else
  ng "下单失败：$CREATE_RESP"
  printf '链路中断，退出。\n'
  exit 1
fi

# 幂等基线：会话会被多轮验收复用，「这会话只有 1 张单」只在全新会话成立，
# 所以只能记基线，比对重复提交前后是否多出订单。
CNT_BEFORE="$(dbq "SELECT COUNT(*) FROM ${BT}order${BT} WHERE session_id = (SELECT id FROM dining_session WHERE session_no='$SESSION_NO')")"
printf '\n=== 第 5 步（可选）：stub 支付确认 ===\n'
PAY_RESP="$(curl -sS --max-time 20 -X POST "$BASE_URL/pay/stub/mock-notify/$ORDER_NO" 2>&1)"
PAY_CODE="$(jcode "$PAY_RESP")"
if [ "$PAY_CODE" = "0" ]; then ok "支付确认成功：$PAY_RESP"; else sk "支付确认未成功（可跳过）：$PAY_RESP"; fi

printf '\n=== 验收项①：不刷新页面看列表 ===\n'
MENU1="$(curl -sS --max-time 20 -H "Authorization: Bearer $TOKEN" "$BASE_URL/mini/shop/$SHOP_ID/menu" 2>&1)"
MENU2="$(curl -sS --max-time 20 -H "Authorization: Bearer $TOKEN" "$BASE_URL/mini/shop/$SHOP_ID/menu" 2>&1)"
MENU_CODE="$(jcode "$MENU1")"
if [ "$MENU_CODE" != "0" ]; then
  ng "菜单接口业务码异常：$MENU1"
elif [ "$(strip_meta "$MENU1")" != "$(strip_meta "$MENU2")" ]; then
  ng "同一会话两次拉取菜单结果不一致（已排除 traceId/ts 差异）"
elif ! printf '%s' "$MENU1" | grep -q "$DISH_ID"; then
  ng "菜单里看不到播种菜品 $DISH_ID"
else
  ok "同一会话两次拉取菜单一致（不刷新页面也稳定），且含播种菜品 $DISH_ID"
fi

printf '\n=== 验收项②：连点两次同一操作 ===\n'
CREATE_RESP2="$(curl -sS --max-time 20 -X POST "$BASE_URL/mini/order/create" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $IDEM_KEY" -H "Content-Type: application/json" -d "$CREATE_BODY" 2>&1)"
ORDER_NO2="$(jstr "$CREATE_RESP2" orderNo)"
if [ -z "$ORDER_NO2" ]; then
  ng "重复提交失败：$CREATE_RESP2"
elif [ "$ORDER_NO" = "$ORDER_NO2" ]; then
  ok "重复提交返回同一订单号 ${ORDER_NO}（幂等生效）"
else
  ng "重复提交产生了不同订单号：$ORDER_NO vs $ORDER_NO2"
fi
CNT_AFTER="$(dbq "SELECT COUNT(*) FROM ${BT}order${BT} WHERE session_id = (SELECT id FROM dining_session WHERE session_no='$SESSION_NO')")"
if [ -n "$CNT_BEFORE" ] && [ -n "$CNT_AFTER" ]; then
  if [ "$CNT_BEFORE" = "$CNT_AFTER" ]; then
    ok "重复提交后该会话订单数未变（${CNT_BEFORE} → ${CNT_AFTER}），没有多出第二张单"
  else
    ng "重复提交后该会话订单数从 ${CNT_BEFORE} 变成 ${CNT_AFTER}（多出了单）"
  fi
else
  sk "无法查库，未核对会话订单数（此项未验证）"
fi

printf '\n=== 验收项③：写完查真值 ===\n'
if ! command -v mysql >/dev/null 2>&1; then
  sk "本机没有 mysql 客户端，无法查库（此项未验证）"
elif [ -z "$DB_PASSWORD" ]; then
  sk "未提供 DB_PASSWORD，未查库（此项未验证）"
else
  ROW="$(dbq_err "SELECT order_no, status, pay_amount, session_id FROM ${BT}order${BT} WHERE order_no='$ORDER_NO'")"
  if printf '%s' "$ROW" | grep -q "^$ORDER_NO"; then
    ok "库里查得到这单：$ROW"
    DB_AMOUNT="$(printf '%s' "$ROW" | awk '{print $3}')"
    if [ -n "$PAY_AMOUNT" ] && [ "$DB_AMOUNT" = "$PAY_AMOUNT" ]; then
      ok "库里的实付金额 $DB_AMOUNT 分 = 预览的应付 $PAY_AMOUNT 分"
    else
      ng "金额对不上：库里 $DB_AMOUNT 分，预览 $PAY_AMOUNT 分"
    fi
    CNT_ORDER="$(dbq "SELECT COUNT(*) FROM ${BT}order${BT} WHERE order_no='$ORDER_NO'")"
    if [ "$CNT_ORDER" = "1" ]; then
      ok "该订单号在库里只有 1 行（连点两次没有产生第二张单）"
    elif [ -z "$CNT_ORDER" ]; then
      sk "无法查库，未核对订单行数（此项未验证）"
    else
      ng "该订单号在库里有 ${CNT_ORDER} 行（期望 1）"
    fi
  else
    ng "库里查不到订单 ${ORDER_NO}：${ROW}"
  fi
fi

printf '\n=== 汇总：PASS %s / FAIL %s / SKIP %s ===\n' "$PASS" "$FAIL" "$SKIP"
[ "$FAIL" -eq 0 ] || exit 1
exit 0
