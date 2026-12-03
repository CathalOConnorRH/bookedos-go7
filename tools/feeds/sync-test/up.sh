#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Live sync check for Feeds: a real FreshRSS (Google Reader API) and a real Miniflux, in throwaway containers on this
# computer, reached from the tablet over USB (adb reverse), with test-only accounts (below; nothing real). Each server
# gets the same two public feeds. `sh up.sh` starts them, `sh up.sh down` removes them.
#   FreshRSS:  server http://localhost:8091/api/greader.php   user feedstest   API password feedstest-api-1
#   Miniflux:  server http://localhost:8092                    user feedstest   password feedstest-pass-1
set -e
export PATH=/opt/homebrew/bin:$PATH
# the throwaway test account of the local containers (not a real secret)
TEST_AUTH="feedstest:feedstest-pass-1"   # gitleaks:allow
ADB="adb"   # adb picks the device from ANDROID_SERIAL when more than one is connected
if [ "$1" = down ]; then
  docker rm -f feeds-test-freshrss feeds-test-miniflux feeds-test-mfdb >/dev/null 2>&1 || true
  docker network rm feeds-test >/dev/null 2>&1 || true
  $ADB reverse --remove tcp:8091 2>/dev/null || true; $ADB reverse --remove tcp:8092 2>/dev/null || true
  echo removed; exit 0
fi
docker network create feeds-test >/dev/null 2>&1 || true
# FreshRSS
docker run -d --name feeds-test-freshrss --network feeds-test -p 127.0.0.1:8091:80 -e TZ=America/Denver -e CRON_MIN=-1 freshrss/freshrss:1.24.3 >/dev/null
sleep 8
docker exec feeds-test-freshrss ./cli/do-install.php --default-user feedstest --auth-type form --environment production --base-url http://localhost:8091 --api-enabled --db-type sqlite >/dev/null
docker exec feeds-test-freshrss ./cli/create-user.php --user feedstest --password feedstest-pass-1 --api-password feedstest-api-1 >/dev/null
docker exec feeds-test-freshrss ./cli/access-permissions.sh >/dev/null 2>&1   # the API refuses sign-in until the new user's files belong to the web server
docker exec feeds-test-freshrss sh -c 'printf "%s\n" "<?xml version=\"1.0\"?><opml version=\"2.0\"><body><outline text=\"Tech\"><outline type=\"rss\" text=\"Daring Fireball\" xmlUrl=\"https://daringfireball.net/feeds/main\"/></outline><outline type=\"rss\" text=\"NASA\" xmlUrl=\"https://www.nasa.gov/feed/\"/></body></opml>" > /tmp/t.opml && ./cli/import-for-user.php --user feedstest --filename /tmp/t.opml && ./cli/actualize-user.php --user feedstest' >/dev/null
# Miniflux
docker run -d --name feeds-test-mfdb --network feeds-test -e POSTGRES_USER=miniflux -e POSTGRES_PASSWORD=miniflux-test-db -e POSTGRES_DB=miniflux postgres:17-alpine >/dev/null
sleep 6
docker run -d --name feeds-test-miniflux --network feeds-test -p 127.0.0.1:8092:8080 -e DATABASE_URL="postgres://miniflux:miniflux-test-db@feeds-test-mfdb/miniflux?sslmode=disable" \
  -e RUN_MIGRATIONS=1 -e CREATE_ADMIN=1 -e ADMIN_USERNAME=feedstest -e ADMIN_PASSWORD=feedstest-pass-1 miniflux/miniflux:2.2.3 >/dev/null
sleep 8
CAT=$(curl -s -u "$TEST_AUTH" http://127.0.0.1:8092/v1/categories | python3 -c "import sys,json; print(json.load(sys.stdin)[0]['id'])")
for u in https://daringfireball.net/feeds/main https://www.nasa.gov/feed/; do
  curl -s -u "$TEST_AUTH" -X POST http://127.0.0.1:8092/v1/feeds -d "{\"feed_url\":\"$u\",\"category_id\":$CAT}" >/dev/null
done
$ADB reverse tcp:8091 tcp:8091 >/dev/null; $ADB reverse tcp:8092 tcp:8092 >/dev/null
echo "up: FreshRSS on 8091, Miniflux on 8092, both forwarded to the tablet"
