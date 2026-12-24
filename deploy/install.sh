#!/bin/bash
# Installs the server that lies next to this file, and goes back to the one before if it does not answer.
# Then lets those in again.txt start over, one name per line, and makes the accounts in people.json. Run with: sudo bash ~/vancsplora-install/install.sh
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "Run this with sudo."; exit 2; }
HERE=$(cd "$(dirname "$0")" && pwd); ME=$(stat -c %U "$HERE"); ROOT=/opt/vancsplora; UNIT=/etc/systemd/system/vancsplora.service
OLD=$(readlink -f $ROOT/current); NEW=$ROOT/releases/$(date +%Y-%m-%d-%H%M%S)
answers() { for _ in $(seq 40); do case "$(curl -s -m 3 http://127.0.0.1:8080/v1/health || true)" in *'"feeds"'*) return 0;; esac; sleep 1.5; done; return 1; }
back() {
  echo "The new version did not work. Going back to the one before."
  ln -sfn "$OLD" $ROOT/current; install -o root -g root -m 644 "$NEW.service.before" $UNIT
  systemctl daemon-reload; systemctl reset-failed vancsplora || true; systemctl restart vancsplora
  answers && echo "The old version runs again." || echo "The old version does not answer either: sudo journalctl -u vancsplora -n 50"
  exit 1
}
mkdir "$NEW"; tar -xf "$HERE/server.tar" -C "$NEW" --strip-components=1 --no-same-owner; chmod -R u=rwX,go=rX "$NEW"
install -m 644 $UNIT "$NEW.service.before"
trap back ERR
install -o root -g root -m 644 "$HERE/vancsplora.service" $UNIT
ln -sfn "$NEW" $ROOT/current
systemctl daemon-reload; systemctl restart vancsplora
answers
echo "The new server runs."
vancsplora() { (cd /; sudo -u vancsplora env DATA_DIR=/var/lib/vancsplora JAVA_OPTS=-Xmx64m $ROOT/current/bin/server "$@"); }
if [ -f "$HERE/again.txt" ]; then
  AGAIN=$HERE/pins-again-$(date +%H%M%S).txt; (umask 077; : > "$AGAIN"); chown "$ME" "$AGAIN"
  while IFS= read -r NAME <&3 || [ -n "$NAME" ]; do [ -z "$NAME" ] || vancsplora again "$NAME" >> "$AGAIN" < /dev/null || echo "Nobody is called $NAME."; done 3< "$HERE/again.txt"
  rm -f "$HERE/again.txt"
  echo "The new PINs are in $AGAIN, readable for you only."
fi
if [ -f "$HERE/people.json" ]; then
  LIST=/var/lib/vancsplora/people.json; OUT=$HERE/pins-$(date +%H%M%S).txt
  install -o vancsplora -g vancsplora -m 600 "$HERE/people.json" $LIST
  (umask 077; vancsplora people $LIST > "$OUT") || { rm -f $LIST; back; }
  rm -f $LIST; chown "$ME" "$OUT"
  CODE=$(grep -oE '[A-Z2-9]{4}(-[A-Z2-9]{4}){4}' "$OUT" | head -1 || true)
  if [ -n "$CODE" ]; then
    COUNT=$(curl -s -m 10 -H 'Content-Type: application/json' --data "{\"code\":\"$CODE\"}" http://127.0.0.1:8080/v1/join/family | { grep -o '"id"' || true; } | wc -l)
    echo "The server knows $COUNT people."
  fi
  rm -f "$HERE/people.json"
  if [ -n "$CODE" ]; then echo "The PINs and the code are in $OUT, readable for you only."; else rm -f "$OUT"; echo "Everyone in people.json is known. The family code stays the same."; fi
fi
trap - ERR
echo "Done."
