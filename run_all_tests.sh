#!/usr/bin/env bash
# Runs every language's tests in parallel and prints one line per language.
# Python, JavaScript and C# use the tools on this machine; Ruby, Java, Go and PHP run in
# throwaway containers (--rm). Nothing here contacts YouTube or the live API.
#   PYTHON=/path/to/venv/bin/python LOGS=/some/dir ./run_all_tests.sh [language ...]
set -uo pipefail
# No first-run side effects (such as a development certificate) from the dotnet command.
export DOTNET_NOLOGO=1 DOTNET_CLI_TELEMETRY_OPTOUT=1 DOTNET_GENERATE_ASPNET_CERTIFICATE=false
root="$(cd "$(dirname "$0")" && pwd)"
logs="${LOGS:-$(mktemp -d)}"
python="${PYTHON:-python3}"
mkdir -p "$logs"
languages=("$@")
[ $# -eq 0 ] && languages=(python javascript csharp ruby java go php)

port="$("$python" -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')"
"$python" "$root/contract/mock_server.py" "$port" & host_mock=$!
mock="transcriptyt-clients-mock-$$"
trap 'kill $host_mock; wait $host_mock 2>/dev/null; docker rm -f "$mock" >/dev/null 2>&1' EXIT
if [[ " ${languages[*]} " =~ \ (ruby|java|go|php)\  ]]; then
  docker run -d --rm --name "$mock" -v "$root:/w:ro" python:3.15-slim python /w/contract/mock_server.py 8099 >/dev/null
fi
sleep 1
local_run() { (cd "$root/$1" && shift && MOCK_API_URL="http://127.0.0.1:$port" "$@"); }
# Shares the mock server's network namespace, so 127.0.0.1:8099 is the mock server.
container() {
  local image="$1"; shift
  docker run --rm --network "container:$mock" -v "$root:/w:ro" -e MOCK_API_URL=http://127.0.0.1:8099 "$image" sh -c "$*"
}

run() {
  case "$1" in
    python) local_run python "$python" -m pytest -q -p no:cacheprovider ;;
    javascript) local_run javascript sh -c 'npm ci --no-fund --no-audit && npm test' ;;
    csharp) local_run csharp dotnet test tests/Transcriptyt.Client.Tests.csproj --nologo ;;
    ruby) container ruby:3-slim 'ruby -v && ruby -w /w/ruby/test/contract_test.rb' ;;
    java) container maven:3-eclipse-temurin-21 \
      'cp -r /w/java /tmp/java && cd /tmp/java && CONTRACT=/w/contract/contract.json mvn -B -ntp verify' ;;
    go) container golang:1-bookworm 'cd /w/go && go version && test -z "$(gofmt -l .)" && go vet ./... && go test -count=1 -v ./...' ;;
    php) container php:8-cli 'php /w/php/tests/run.php' ;;
    *) echo "unknown language $1"; return 2 ;;
  esac
}

pids=()
for language in "${languages[@]}"; do run "$language" >"$logs/$language.log" 2>&1 & pids+=($!); done
failed=0
for i in "${!languages[@]}"; do
  if wait "${pids[$i]}"; then echo "PASS ${languages[$i]}"; else echo "FAIL ${languages[$i]}"; failed=1; fi
done
echo "Logs: $logs"
exit $failed
