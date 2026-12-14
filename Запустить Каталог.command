#!/bin/zsh
set -euo pipefail

cd -- "${0:A:h}"
./gradlew --no-daemon installDist
exec ./build/install/catalog/bin/catalog "$@"
