#!/usr/bin/env bash
set -euo pipefail

# Kịch bản cài đặt & khởi chạy dịch vụ AI Moderation (BS01) trên VPS InstaBox (/data/workspace).
APP_ROOT="/data/workspace/educonnect-ai-moderation"
mkdir -p "$APP_ROOT/server/model_bundle" "$APP_ROOT/dataset"

cd "$APP_ROOT"
if [ ! -d ".venv" ]; then
  uv venv .venv
fi

uv pip install --python "$APP_ROOT/.venv/bin/python" \
  --index-url https://download.pytorch.org/whl/cpu \
  torch

uv pip install --python "$APP_ROOT/.venv/bin/python" \
  -r "$APP_ROOT/server/requirements.txt"

if [ ! -f "$APP_ROOT/.env" ]; then
  TOKEN="ec_mod_$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')"
  cat > "$APP_ROOT/.env" <<EOF
EDUCONNECT_AI_API_KEY=$TOKEN
EDUCONNECT_MODEL_DIR=$APP_ROOT/server/model_bundle
EDUCONNECT_DATASET_DIR=$APP_ROOT/dataset
EDUCONNECT_QUANTIZE_INT8=1
EOF
  chmod 600 "$APP_ROOT/.env"
fi

sudo cp "$APP_ROOT/server/educonnect-moderation.service" /etc/systemd/system/educonnect-moderation.service
sudo systemctl daemon-reload
sudo systemctl enable --now educonnect-moderation.service
sudo systemctl restart educonnect-moderation.service
sleep 4
curl -fsS http://127.0.0.1:8090/health
echo ""
instabox-port publish 8090
