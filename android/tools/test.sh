#!/usr/bin/env bash
# Unit test: Data.kt + NewsLogicTest (JUnit)। Jar cache: app/build/test-libs (একবার download)।
set -euo pipefail
PROJ="$(cd "$(dirname "$0")/.." && pwd)"
TOOLS="$HOME/workspace/tools"
export JAVA_HOME="$TOOLS/jdk-17.0.21.1+2"
JAVA="$JAVA_HOME/bin/java"
KOTLIN_DIR="$TOOLS/kotlin"
LIBS="$PROJ/app/build/test-libs"; mkdir -p "$LIBS"
dl() { [ -f "$LIBS/$1" ] || curl -sL -o "$LIBS/$1" "$2"; }
dl junit-4.13.2.jar https://repo1.maven.org/maven2/junit/junit/4.13.2/junit-4.13.2.jar
dl hamcrest-core-1.3.jar https://repo1.maven.org/maven2/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar
dl json-20240303.jar https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
OUT="$(mktemp -d)"
"$JAVA" -Xmx1024m -cp "$KOTLIN_DIR/kotlin-compiler-embeddable.jar:$KOTLIN_DIR/kotlin-stdlib.jar:$KOTLIN_DIR/coroutines.jar:$KOTLIN_DIR/annotations.jar:$KOTLIN_DIR/trove4j.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 \
  -cp "$KOTLIN_DIR/kotlin-stdlib.jar:$LIBS/junit-4.13.2.jar:$LIBS/json-20240303.jar" -d "$OUT" \
  "$PROJ/app/src/main/java/com/khoborpata/app/Data.kt" \
  "$PROJ/app/src/test/java/com/khoborpata/app/NewsLogicTest.kt"
"$JAVA" -cp "$OUT:$KOTLIN_DIR/kotlin-stdlib.jar:$LIBS/junit-4.13.2.jar:$LIBS/hamcrest-core-1.3.jar:$LIBS/json-20240303.jar" \
  org.junit.runner.JUnitCore com.khoborpata.app.NewsLogicTest com.khoborpata.app.UpdateAndRefreshTest
