#!/usr/bin/env bash
# Puxa as páginas da wiki do ai-memory (deste projeto) pra docs/. Por quê: CLAUDE.md, seção Escrita.
set -euo pipefail

raiz=$(cd "$(dirname "$0")/../.." && pwd)
cd "$raiz"

command -v ai-memory >/dev/null || { echo "ai-memory não instalado" >&2; exit 1; }

escopo=$(ai-memory call memory_status '{}' 2>/dev/null) || { echo "ai-memory fora do ar" >&2; exit 1; }
workspace=$(jq -r .scope.workspace <<<"$escopo")
projeto=$(jq -r .scope.project <<<"$escopo")
project_id=$(ai-memory call memory_resolve_write_target \
  "$(jq -nc --arg w "$workspace" --arg p "$projeto" '{workspace:$w,project:$p}')" 2>/dev/null | jq -r .project_id)
data_dir=$(ai-memory status 2>/dev/null | sed -n 's/^ *data-dir: *//p')

origem=$(find "$data_dir/wiki" -mindepth 2 -maxdepth 2 -type d -name "$project_id" | head -1)
[ -n "$origem" ] || { echo "pasta do projeto $projeto ($project_id) não achada em $data_dir/wiki" >&2; exit 1; }

# Só as páginas da wiki; _meta, logs e sessões são internos do ai-memory.
rsync -rt --itemize-changes \
  --exclude '_meta.md' --exclude 'log-*.md' --exclude 'sessions/' \
  --include '*/' --include '*.md' --exclude '*' --prune-empty-dirs \
  "$origem/" docs/

# Não apaga nada: só avisa o que está em docs/ e não existe mais na wiki.
(cd docs && find . -name '*.md' -printf '%P\n') | while read -r f; do
  [ -e "$origem/$f" ] || echo "só em docs/ (não está na wiki): docs/$f"
done
