#!/usr/bin/env bash
# Plain-JVM checks of the WebView navigation rules (AN-129); needs only a JDK.
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac --release 11 -encoding UTF-8 -d "$out" \
  src/io/github/wenlin_w/agentnexus/WebViewNav.java \
  test/io/github/wenlin_w/agentnexus/WebViewNavTest.java
java -cp "$out" io.github.wenlin_w.agentnexus.WebViewNavTest
