#!/usr/bin/env bash
# Build cloud-plugin-backup-alletra for cloudstack-primera_alletraMP-backup against ACS 4.22.1.1.
# Copies the module into the ACS tree, then compiles with javac against
# already-built ACS target jars (avoids a 33-module Maven reactor).
# Does not modify a running cluster.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ACS_REF="${ACS_REF:-4.22.1.1}"
ACS_DIR="${ACS_DIR:-$ROOT/../cloudstack}"
if [[ -z "${JAVA_HOME:-}" || ! -x "${JAVA_HOME}/bin/java" ]]; then
    if [[ -x /usr/lib/jvm/java-11-openjdk-amd64/bin/java ]]; then
        JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
    fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then
    export JAVA_HOME
    export PATH="$JAVA_HOME/bin:${PATH:-/usr/bin}"
fi

if [[ ! -f "$ROOT/plugin/backup-alletra/pom.xml" ]]; then
    echo "missing $ROOT/plugin/backup-alletra" >&2
    exit 1
fi

if [[ ! -f "$ACS_DIR/plugins/pom.xml" ]]; then
    echo "ACS tree not found at $ACS_DIR" >&2
    echo "Clone: git clone --branch $ACS_REF --depth 1 https://github.com/apache/cloudstack.git $ACS_DIR" >&2
    exit 1
fi

rm -rf "$ACS_DIR/plugins/backup/alletra"
cp -a "$ROOT/plugin/backup-alletra" "$ACS_DIR/plugins/backup/alletra"
python3 "$ROOT/packaging/insert-acs-module.py" "$ACS_DIR/plugins/pom.xml"

need_jar() {
    local path=$1
    if [[ ! -f "$path" ]]; then
        echo "missing $path — build ACS $ACS_REF first, or run: mvn -pl plugins/backup/alletra -am package -DskipTests" >&2
        exit 1
    fi
}

ACS_CP_JARS=(
    "$ACS_DIR/api/target/cloud-api-${ACS_REF}.jar"
    "$ACS_DIR/utils/target/cloud-utils-${ACS_REF}.jar"
    "$ACS_DIR/engine/schema/target/cloud-engine-schema-${ACS_REF}.jar"
    "$ACS_DIR/engine/api/target/cloud-engine-api-${ACS_REF}.jar"
    "$ACS_DIR/framework/db/target/cloud-framework-db-${ACS_REF}.jar"
    "$ACS_DIR/framework/config/target/cloud-framework-config-${ACS_REF}.jar"
    "$ACS_DIR/framework/managed-context/target/cloud-framework-managed-context-${ACS_REF}.jar"
    "$ACS_DIR/core/target/cloud-core-${ACS_REF}.jar"
)
for j in "${ACS_CP_JARS[@]}"; do
    need_jar "$j"
done

m2() {
    find "$HOME/.m2/repository/$1" -name "$2" | head -1
}

JACKSON=$(m2 com/fasterxml/jackson/core/jackson-databind jackson-databind-2.13.3.jar)
JACKSON_CORE=$(m2 com/fasterxml/jackson/core/jackson-core jackson-core-2.13.3.jar)
JACKSON_ANN=$(m2 com/fasterxml/jackson/core/jackson-annotations jackson-annotations-2.13.3.jar)
HTTPCLIENT=$(m2 org/apache/httpcomponents/httpclient httpclient-4.5.14.jar)
HTTPCORE=$(m2 org/apache/httpcomponents/httpcore httpcore-4.4.16.jar)
GSON=$(m2 com/google/code/gson/gson gson-2.10.1.jar)
LOG4J=$(m2 org/apache/logging/log4j/log4j-api log4j-api-2.19.0.jar)
LOG4J_CORE=$(m2 org/apache/logging/log4j/log4j-core log4j-core-2.19.0.jar)
INJECT=$(m2 javax/inject/javax.inject javax.inject-1.jar)
JUNIT=$(m2 junit/junit junit-4.13.2.jar)
HAMCREST=$(m2 org/hamcrest/hamcrest-core hamcrest-core-1.3.jar)
MOCKITO=$(m2 org/mockito/mockito-core mockito-core-5.16.1.jar)
BYTEBUDDY=$(m2 net/bytebuddy/byte-buddy 'byte-buddy-1*.jar')
BYTEBUDDY_AGENT=$(m2 net/bytebuddy/byte-buddy-agent 'byte-buddy-agent-1*.jar')
OBJENESIS=$(m2 org/objenesis/objenesis 'objenesis-3*.jar')
SPRING_TEST=$(m2 org/springframework/spring-test spring-test-5.3.26.jar)
SPRING_CORE=$(m2 org/springframework/spring-core spring-core-5.3.26.jar)
SPRING_JCL=$(m2 org/springframework/spring-jcl spring-jcl-5.3.26.jar)
COMMONS_LANG=$(m2 commons-lang/commons-lang commons-lang-2.6.jar)

for v in JACKSON JACKSON_CORE JACKSON_ANN HTTPCLIENT HTTPCORE GSON LOG4J JUNIT HAMCREST MOCKITO BYTEBUDDY OBJENESIS SPRING_TEST SPRING_CORE COMMONS_LANG; do
    eval "p=\${$v}"
    if [[ -z "$p" || ! -f "$p" ]]; then
        echo "missing Maven jar for $v under ~/.m2 — needed to compile tests" >&2
        exit 1
    fi
done

STAGE="$ROOT/dist/compile"
rm -rf "$STAGE"
mkdir -p "$STAGE/classes" "$STAGE/test-classes"
CP=$(IFS=:; echo "${ACS_CP_JARS[*]}"):$JACKSON:$JACKSON_CORE:$JACKSON_ANN:$HTTPCLIENT:$HTTPCORE:$GSON:$LOG4J:${LOG4J_CORE:-}:$INJECT

mapfile -t SRC < <(find "$ROOT/plugin/backup-alletra/src/main/java" -name '*.java' | sort)
echo "javac $(command -v javac) ${#SRC[@]} sources"
javac --release 11 -cp "$CP" -d "$STAGE/classes" "${SRC[@]}"

mkdir -p "$STAGE/classes/META-INF/cloudstack/backup-alletra"
cp -a "$ROOT/plugin/backup-alletra/src/main/resources/META-INF/cloudstack/backup-alletra/." \
    "$STAGE/classes/META-INF/cloudstack/backup-alletra/"

TEST_CP="$CP:$STAGE/classes:$JUNIT:$HAMCREST:$MOCKITO:$BYTEBUDDY:${BYTEBUDDY_AGENT:-}:$OBJENESIS:$SPRING_TEST:$SPRING_CORE:${SPRING_JCL:-}:$COMMONS_LANG"
mapfile -t TSRC < <(find "$ROOT/plugin/backup-alletra/src/test/java" -name '*.java' | sort)
echo "javac ${#TSRC[@]} tests"
javac --release 11 -cp "$TEST_CP" -d "$STAGE/test-classes" "${TSRC[@]}"

TESTS=(
    org.apache.cloudstack.backup.alletra.AlletraNamingTest
    org.apache.cloudstack.backup.alletra.AlletraBackupGenerationTest
    org.apache.cloudstack.backup.alletra.AlletraDiskInventoryTest
    org.apache.cloudstack.backup.alletra.AlletraVolumeSetClientTest
    org.apache.cloudstack.backup.alletra.AlletraBackupProviderTest
)
echo "junit ${TESTS[*]}"
java -cp "$TEST_CP:$STAGE/test-classes" org.junit.runner.JUnitCore "${TESTS[@]}"

mkdir -p "$ROOT/dist" "$ACS_DIR/plugins/backup/alletra/target"
JAR="$ROOT/dist/cloud-plugin-backup-alletra-${ACS_REF}.jar"
jar cf "$JAR" -C "$STAGE/classes" .
cp -a "$JAR" "$ACS_DIR/plugins/backup/alletra/target/"
ls -l "$JAR"
