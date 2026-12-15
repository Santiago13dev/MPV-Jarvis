#!/bin/bash
# ============================================================
# Despliegue seguro — NO borra volúmenes ni datos
# USO: bash scripts/deploy.sh          (desde /opt/MPV-Jarvis)
#
# Orden pensado para no dejar el bot caído:
#   1. Revisa el .env ANTES de tocar nada (el backend se niega a arrancar
#      en producción con claves de ejemplo; mejor enterarse aquí).
#   2. Backup de la BD + copia de las FAQs en CSV.
#   3. git pull + build mientras el bot sigue atendiendo.
#   4. Reinicio y espera hasta que el backend responda sano.
# ============================================================

set -e

COMPOSE_FILE="docker-compose.prod.yml"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR/.."

echo "🚀 Iniciando despliegue seguro..."

# ── 1. Revisión del .env ────────────────────────────────────
echo "🔐 Paso 1: Revisando .env..."
if [ ! -f .env ]; then
    echo "❌ No existe .env en $(pwd). Copia .env.example a .env y llena los valores reales."
    exit 1
fi

env_val() {
    # Último valor de la variable, sin comillas alrededor. No usa 'source' para no ejecutar nada del archivo.
    grep -E "^$1=" .env | tail -1 | cut -d= -f2- | sed -e "s/^[\"']//" -e "s/[\"']\$//"
}

# Mismos valores de ejemplo que rechaza ProductionSecretsCheck.java
INSECURE="devsecret devsecretlongstringforjwtatleast64charslongfortesting123456789 admin123 admin@example.com tu@email.com
ACA_UN_SECRET_MINIMO_64_CHARS_PARA_JWT_SEGURO CAMBIA_ESTO_por_una_cadena_aleatoria_de_al_menos_64_caracteres
miNegocioWhatsappMVP2026SecretoSuperLargoYAleatorioParaJWT123456789 tu_password_seguro ACA_TU_SECRET_WEBHOOK
ACA_TU_PASSWORD_SEGURO CAMBIA_ESTO_por_una_contraseña_segura ACA_TU_API_KEY_GROQ"

PROBLEMS=0
check_var() {  # nombre, largo mínimo (0 = solo que no esté vacío)
    local name="$1" min="$2" value
    value="$(env_val "$name")"
    if [ -z "$value" ]; then
        echo "   ❌ $name está vacío o no existe"; PROBLEMS=$((PROBLEMS + 1)); return
    fi
    for bad in $INSECURE; do
        if [ "$value" = "$bad" ]; then
            echo "   ❌ $name todavía tiene el valor de ejemplo"; PROBLEMS=$((PROBLEMS + 1)); return
        fi
    done
    if [ "$min" -gt 0 ] && [ "${#value}" -lt "$min" ]; then
        echo "   ⚠️  $name es corto (${#value} caracteres, se recomiendan $min). Arranca, pero conviene cambiarlo."
    fi
}

# POSTGRES_PASSWORD solo se valida que exista: Postgres guarda la contraseña con la que se creó la base,
# así que cambiarla solo en el .env dejaría al backend sin acceso. Si es de ejemplo, solo se avisa.
PG_PASS="$(env_val POSTGRES_PASSWORD)"
if [ -z "$PG_PASS" ]; then
    echo "   ❌ POSTGRES_PASSWORD está vacío o no existe"; PROBLEMS=$((PROBLEMS + 1))
elif [ "$PG_PASS" = "ACA_TU_PASSWORD_SEGURO" ] || [ "$PG_PASS" = "tu_password_seguro" ]; then
    echo "   ⚠️  POSTGRES_PASSWORD es el de ejemplo. No lo cambies solo aquí (ver docs/DESPLIEGUE.md)."
fi
check_var JWT_SECRET 64
check_var WA_WEBHOOK_SECRET 24
check_var ADMIN_EMAIL 0
check_var ADMIN_PASSWORD 12
check_var GROQ_API_KEY 0

AI_MODEL_VALUE="$(env_val AI_MODEL)"
case "$AI_MODEL_VALUE" in
    llama3-8b-8192|llama-3.1-8b-instant|llama-3.3-70b-versatile|llama3-70b-8192)
        echo "   ❌ AI_MODEL=$AI_MODEL_VALUE ya no existe en Groq. Usa AI_MODEL=openai/gpt-oss-20b"
        PROBLEMS=$((PROBLEMS + 1)) ;;
esac

if [ "$PROBLEMS" -gt 0 ]; then
    echo ""
    echo "❌ El .env tiene $PROBLEMS problema(s). No se tocó nada: el bot sigue funcionando con la versión anterior."
    echo "   Para generar claves seguras:  openssl rand -base64 48"
    echo "   Corrige el .env (nano .env) y vuelve a correr: bash scripts/deploy.sh"
    exit 1
fi
echo "   ✅ .env correcto"

# ── 2. Backup ───────────────────────────────────────────────
echo "📦 Paso 2: Creando backup..."
bash "$SCRIPT_DIR/backup-db.sh"

# ── 3. Cambios + build (el bot sigue atendiendo mientras tanto) ─
echo "📥 Paso 3: Obteniendo cambios..."
if [ -d ".git" ]; then
    git pull origin master || git pull origin main
fi

echo "🔨 Paso 4: Reconstruyendo contenedores (el bot sigue atendiendo)..."
docker compose -f "$COMPOSE_FILE" build

# ── 4. Reinicio (NO borra volúmenes: nunca usar 'down -v') ──
echo "🔄 Paso 5: Reiniciando con la versión nueva..."
docker compose -f "$COMPOSE_FILE" up -d

# ── 5. Esperar a que el backend esté sano ──────────────────
echo "⏳ Paso 6: Esperando a que el backend arranque (hasta 3 minutos)..."
STATUS="starting"
for _ in $(seq 1 36); do
    STATUS="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' wamvp_backend 2>/dev/null || echo missing)"
    [ "$STATUS" = "healthy" ] && break
    sleep 5
done

docker compose -f "$COMPOSE_FILE" ps

if [ "$STATUS" != "healthy" ]; then
    echo ""
    echo "❌ El backend no quedó sano (estado: $STATUS). Últimas líneas del log:"
    docker logs wamvp_backend --tail 40 2>&1 | grep -E "ERROR|Seguridad|Exception|insegura" | tail -15 || true
    echo ""
    echo "   Log completo:  docker logs wamvp_backend --tail 100"
    echo "   Si dice 'Configuración insegura', corrige el .env y vuelve a correr este script."
    echo "   Los datos NO se perdieron: el backup está en /root/backups/whatsapp-mvp"
    exit 1
fi

echo ""
echo "✅ Despliegue completado: backend sano."
echo ""
echo "Siguiente: escribe 'hola' al WhatsApp del restaurante desde otro celular y revisa el panel."
echo "   docker logs wamvp_backend --tail 50"
echo "   docker logs wamvp_whatsapp --tail 30"
