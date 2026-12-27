#!/bin/bash
# Ключи телефонов Valet: invite <имя> | list | revoke <имя>. Пишет только в $HERMES_HOME/valet/:
# devices.txt (имя \t ключ \t дата, 0600) и devices.caddy (матчер @device для Caddy). Перезагрузку Caddy делает
# хост (systemd path-юнит на devices.caddy). Работает и из контейнера Hermes (HERMES_HOME=/opt/data), и с хоста.
set -euo pipefail
HOME_DIR=${HERMES_HOME:-/root/.hermes}
DIR="$HOME_DIR/valet"
F="$DIR/devices.txt"; OUT="$DIR/devices.caddy"
cmd=${1:-}; name=${2:-}
umask 077
mkdir -p "$DIR"; touch "$F"

render() {
  if [ -s "$F" ]; then
    # В конфиг Caddy попадают только ключи из букв и цифр: строка с чем-то ещё пропускается.
    { printf '@device {\n'; cut -f2 "$F" | grep -E '^[A-Za-z0-9]{20,64}$' | while read -r t; do printf '\theader Authorization "Bearer %s"\n' "$t"; done; printf '}\n'; } > "$OUT.new"
  else
    printf '@device expression false\n' > "$OUT.new"
  fi
  cat "$OUT.new" > "$OUT"; rm -f "$OUT.new"   # на место: файл примонтирован в Caddy
}

# Имя телефона: буквы, цифры, пробел, точка, дефис, подчёркивание; до 40 знаков, не с дефиса.
check_name() {
  if ! printf '%s' "$name" | LC_ALL=C.UTF-8 grep -qE '^[[:alnum:]_.][[:alnum:] _.-]{0,39}$' || [ "$(printf '%s' "$name" | wc -l)" -ne 0 ]; then
    echo "Имя телефона: буквы, цифры, пробел, точка, дефис; до 40 знаков" >&2; exit 1
  fi
}
without() { awk -F'\t' -v n="$name" '$1 != n' "$F"; }

case "$cmd" in
  invite)
    [ -n "$name" ] || { echo "Нужно имя телефона: invite \"Pixel\"" >&2; exit 1; }
    check_name
    HOST=$(cat "$DIR/host" 2>/dev/null || true)
    [ -n "$HOST" ] || { echo "Нет $DIR/host — сначала install.sh на хосте" >&2; exit 1; }
    TOKEN=$(head -c 32 /dev/urandom | base64 | tr -d '/+=' | head -c 43)
    without > "$F.new" || true
    printf '%s\t%s\t%s\n' "$name" "$TOKEN" "$(date -u +%FT%TZ)" >> "$F.new"
    cat "$F.new" > "$F"; rm -f "$F.new"
    render
    echo "Телефон «${name}» добавлен. Ссылка-приглашение (это ключ телефона, не публикуй):"
    echo "https://$HOST/valet/connect#$TOKEN"
    ;;
  list)
    if [ -s "$F" ]; then echo "Телефоны:"; cut -f1,3 "$F" | sed 's/\t/ · /; s/^/  /'; else echo "Телефонов нет."; fi
    ;;
  revoke)
    [ -n "$name" ] || { echo "Нужно имя телефона: revoke \"Pixel\"" >&2; exit 1; }
    check_name
    awk -F'\t' -v n="$name" '$1 == n { f = 1 } END { exit !f }' "$F" || { echo "Нет телефона «${name}»" >&2; exit 1; }
    without > "$F.new" || true; cat "$F.new" > "$F"; rm -f "$F.new"
    render
    echo "Телефон «${name}» отозван: его ключ больше не принимается."
    ;;
  render) render ;;
  *) echo "invite <имя> | list | revoke <имя>" >&2; exit 1 ;;
esac
