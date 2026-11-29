#!/usr/bin/env bash
# Fails if a state update calls the wallet. `MutableStateFlow.update { … }` runs its lambda again whenever the state
# changed while it ran, and a suspend call compiles inside it (update is inline): a payment or a move made there is
# made again as soon as anything else updates the state meanwhile (a balance, the connection). What the new state
# needs is done or read first, then the update only copies it in (docs/DEVELOPMENT.md, "State updates").
set -euo pipefail
cd "$(dirname "$0")/.."

hits=$(
  find app/src/main feature/*/src/main core/*/src/main brand-examples/*/code -name '*.kt' -print0 | sort -z |
    xargs -0 python3 -I -c '
import re, sys
for path in sys.argv[1:]:
    text = open(path, encoding="utf-8").read()
    for start in re.finditer(r"\.update\s*\{", text):
        i, depth = start.end(), 1
        while depth and i < len(text):
            depth += {"{": 1, "}": -1}.get(text[i], 0)
            i += 1
        body = text[start.end() : i - 1]
        if re.search(r"\bwallet\.", body):
            line = text.count("\n", 0, start.start()) + 1
            print(f"{path}:{line}: " + " ".join(body.split())[:120])
'
)
if [[ -n "$hits" ]]; then
  echo "A state update that calls the wallet (call it before the update, which may run more than once):"
  echo "$hits" | sed 's/^/  /'
  exit 1
fi
echo "State update check passed: no state update calls the wallet."
