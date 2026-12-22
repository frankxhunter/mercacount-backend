#!/usr/bin/env bash
# Ejecutar desde npm tras empaquetar el backend. Solo usa una base desechable.
set -euo pipefail
cd "$(dirname "$0")/../.."
jars=(target/mercacount-*.jar)
[[ ${#jars[@]} == 1 && -f ${jars[0]} ]] || { echo 'Ejecuta mvn -DskipTests package'; exit 1; }
umask 077
log=$(mktemp)
password=$(openssl rand -hex 24)
container=$(docker run --rm --tmpfs /var/lib/postgresql/data -p 127.0.0.1::5432 -d -e POSTGRES_PASSWORD="$password" postgres:15)
cleanup() {
  if [[ -n ${pid:-} ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" || true; fi
  docker stop "$container" >/dev/null
  rm -f "$log"
}
trap cleanup EXIT
port=$(docker port "$container" 5432/tcp | cut -d: -f2)
export MCP_OAUTH_CLIENTS='[{"id":"https://chatgpt.com/oauth/client.json","name":"ChatGPT","redirectUri":"https://chatgpt.com/connector_platform_oauth_redirect"},{"id":"https://claude.ai/oauth/mcp-oauth-client-metadata","name":"Claude","redirectUri":"https://claude.ai/api/mcp/auth_callback"}]'
export MCP_WORKER_URL=http://127.0.0.1:18953
export MCP_PROFILE_KEY=$(openssl rand -hex 32)
export MCP_INTROSPECTION_SECRET=$(openssl rand -hex 32)
env -i PATH="$PATH" HOME="$HOME" SERVER_ADDRESS=127.0.0.1 SERVER_PORT=18952 \
  SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:$port/postgres" MY_USER=postgres MY_PASSWORD="$password" \
  GOOGLE_CLIENT_ID=local JWT_SECRET="$(openssl rand -hex 32)" CATALOG_SYNC_CRON=- \
  MAIL_HOST=127.0.0.1 MAIL_PORT=1 MAIL_USERNAME=local MAIL_PASSWORD=local \
  MCP_LIST_WRITE_ENABLED=true MCP_OAUTH_ENABLED=true MCP_OAUTH_KEY="$(openssl rand -hex 32)" MCP_OAUTH_PILOT_IDS=1 \
  MCP_INTROSPECTION_SECRET="$MCP_INTROSPECTION_SECRET" MCP_PROFILE_KEY="$MCP_PROFILE_KEY" \
  MCP_OAUTH_CLIENTS="$MCP_OAUTH_CLIENTS" MCP_WORKER_URL="$MCP_WORKER_URL" \
  java -jar "${jars[0]}" >"$log" 2>&1 &
pid=$!
for i in {1..120}; do
  if grep -q 'Started Application' "$log"; then break; fi
  if ! kill -0 "$pid" || (( i == 120 )); then
    grep -E 'Caused by:|ERROR|Description:|Error|Exception|java:|env:' "$log" | head -10
    exit 1
  fi
  sleep 1
done
docker exec -i "$container" psql -U postgres -q -v ON_ERROR_STOP=1 <<'SQL'
CREATE EXTENSION pgcrypto;
INSERT INTO users(email, role, email_verified, password)
VALUES ('pilot@example.test','USER',true,'{bcrypt}'||crypt('Testing-1abc',gen_salt('bf')));
INSERT INTO users(email, role, email_verified, password)
VALUES ('other@example.test','USER',true,'{bcrypt}'||crypt('Testing-1abc',gen_salt('bf')));
UPDATE users SET postal_code='28001';
INSERT INTO warehouses(store,code,last_sync_finished_at,last_sync_status) VALUES('mercadona','demo',now(),'OK');
INSERT INTO postal_code_warehouses(store,postal_code,warehouse_id,resolved_at) VALUES('mercadona','28001',1,now());
INSERT INTO products(warehouse_id,external_id,name,search_name,packaging,unit_price_cents,last_synced_at)
VALUES(1,'31','Leche','leche','1 l',100,now()),(1,'32','Tomate','tomate','400 g',120,now()),(1,'33','Pasta','pasta','12 placas',150,now());
INSERT INTO shopping_lists(name,created_by,created_at) VALUES('Familia',1,now());
INSERT INTO list_members(list_id,user_id,joined_at) VALUES(1,1,now()),(1,2,now());
INSERT INTO items(list_id,product_id,quantity,kind,state,added_by,created_at)
VALUES(1,1,1,'once','active',1,now()),(1,2,1,'once','active',1,now());
INSERT INTO item_participants VALUES(1,1),(2,1),(1,2),(2,2);
SQL
cd mcp
node integration/oauth.mjs
