#!/usr/bin/env bash
# Crea Empresa A y Empresa B via la API real (gateway :8080) y deja los tokens
# en .security-env (git-ignored). Idempotente: si el usuario ya existe, hace login.
set -euo pipefail

cd "$(dirname "$0")/../.."   # raiz del repo, para `docker compose exec`
GW=http://localhost:8080/api/v1

# Password de laboratorio: se genera una vez y queda solo en .security-env (git-ignored).
# Para reutilizar un stack ya sembrado: AUDIT_PASSWORD='...' ./security/repro/seed.sh
if [ -f .security-env ]; then
  source .security-env
fi
LAB_PASS="${AUDIT_PASSWORD:-${LAB_PASS:-$(openssl rand -hex 16)}}"

# El rate limit residual de corridas previas romperia el register/login de la siembra.
docker compose exec -T redis sh -c \
  "redis-cli --scan --pattern 'rate_limit:*' | xargs -r redis-cli DEL" >/dev/null

seed_one() {
  local email=$1 company=$2 slug=$3

  # 1. Registro: queda pendiente en Redis, no crea usuario en Postgres (DS-020)
  curl -s -X POST "$GW/auth/register" -H 'Content-Type: application/json' \
    -d "{\"name\":\"$company\",\"email\":\"$email\",\"password\":\"$LAB_PASS\",\"companyName\":\"$company\",\"companySlug\":\"$slug\"}" >/dev/null || true

  # 2. Leer el token de verificacion de Redis (equivale a hacer clic en el email)
  local token
  token=$(docker compose exec -T redis redis-cli --raw GET "temp-register:email:$email" | tr -d '"')
  if [ -n "$token" ]; then
    curl -s -X POST "$GW/auth/verify-email" -H 'Content-Type: application/json' \
      -d "{\"email\":\"$email\",\"token\":\"$token\"}" >/dev/null
  fi

  # 3. Login: devuelve accessToken, refreshToken y tenant
  curl -s -X POST "$GW/auth/login" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$email\",\"password\":\"$LAB_PASS\"}"
}

resp_a=$(seed_one owner.a@audit-test.local 'Empresa Audit A' audit-a)
resp_b=$(seed_one owner.b@audit-test.local 'Empresa Audit B' audit-b)

TENANT_A=$(jq -r '.data.activeTenant.id' <<<"$resp_a")
TENANT_B=$(jq -r '.data.activeTenant.id' <<<"$resp_b")
TOKEN_A=$(jq -r '.data.accessToken' <<<"$resp_a")
TOKEN_B=$(jq -r '.data.accessToken' <<<"$resp_b")

cat > .security-env <<EOF
export GW=$GW
export LAB_PASS='$LAB_PASS'
export TENANT_A=$TENANT_A
export TENANT_B=$TENANT_B
export TOKEN_A='$TOKEN_A'
export TOKEN_B='$TOKEN_B'
EOF

echo "TENANT_A=$TENANT_A"
echo "TENANT_B=$TENANT_B"
echo "A -> GET productos: $(curl -s -o /dev/null -w '%{http_code}' "$GW/core/productos?tenantId=$TENANT_A" -H "Authorization: Bearer $TOKEN_A")"
echo "B -> GET productos: $(curl -s -o /dev/null -w '%{http_code}' "$GW/core/productos?tenantId=$TENANT_B" -H "Authorization: Bearer $TOKEN_B")"
