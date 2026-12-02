#!/usr/bin/env bash
# JVM tests and Kotlin source checks when Android AAPT2 is unavailable (usually ARM hosts).
# Usage: scripts/compile-check-arm.sh [project directory]
set -euo pipefail
project=$(cd "${1:-$(dirname "$0")/..}" && pwd)
if [[ -n "${FIELD_ANDROIDENV:-}" ]]; then
    toolchain=$(cd "$FIELD_ANDROIDENV" && pwd)
    export JAVA_HOME="${JAVA_HOME:-$toolchain/jdk}"
    export ANDROID_HOME="${ANDROID_HOME:-$toolchain/sdk}"
    export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$toolchain/gradle-home}"
    kotlinc="${KOTLINC:-$toolchain/kotlinc/bin/kotlinc}"
    compose="${FIELD_COMPOSE_COMPILER_PLUGIN:-$toolchain/kotlinc/lib/compose-compiler-plugin.jar}"
elif [[ -n "${ANDROID_HOME:-}" ]]; then
    : "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation.}"
    export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
    kotlinc="${KOTLINC:-$(command -v kotlinc || true)}"
    if [[ -z "$kotlinc" ]]; then
        echo "Set KOTLINC to a Kotlin 2.1.0 compiler, or set FIELD_ANDROIDENV to a bundled toolchain." >&2
        exit 1
    fi
    compose="${FIELD_COMPOSE_COMPILER_PLUGIN:-}"
else
    echo "Set FIELD_ANDROIDENV to a bundled Android toolchain root, or ANDROID_HOME to an Android SDK path." >&2
    exit 1
fi
export PATH="$JAVA_HOME/bin:$PATH"
if [[ ! -x "$JAVA_HOME/bin/java" ]]; then
    echo "JAVA_HOME must point to a JDK 17 installation (expected bin/java)." >&2
    exit 1
fi
if [[ ! -f "$ANDROID_HOME/platforms/android-36/android.jar" ]]; then
    echo "ANDROID_HOME must contain Android SDK platform 36 (platforms/android-36/android.jar)." >&2
    exit 1
fi
cd "$project"

scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
cat > "$scratch/classpaths.gradle.kts" <<'GRADLE'
allprojects {
    afterEvaluate {
        if (path == ":app") tasks.register("writeArmClasspaths") {
            doLast {
                val output = file(System.getProperty("fieldClasspathDir"))
                for (name in listOf("debugCompileClasspath", "releaseCompileClasspath", "debugAndroidTestCompileClasspath")) {
                    val jars = configurations.getByName(name).incoming.artifactView {
                        componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                        lenient(true)
                        attributes { attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar") }
                    }.files
                    output.resolve(name).writeText(jars.joinToString(":"))
                }
            }
        }
    }
}
GRADLE

./gradlew --no-daemon -Pkotlin.compiler.execution.strategy=in-process \
    -I "$scratch/classpaths.gradle.kts" "-DfieldClasspathDir=$scratch" \
    :core:test :core:testFixturesClasses :netbox:test \
    :app:generateDebugBuildConfig :app:generateReleaseBuildConfig :app:writeArmClasspaths

if [[ -z "$compose" ]]; then
    kotlin_version=$(sed -nE 's/^[[:space:]]*kotlin[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' gradle/libs.versions.toml | head -n1)
    if [[ -z "$kotlin_version" ]]; then
        echo "Could not read the Kotlin version from gradle/libs.versions.toml." >&2
        exit 1
    fi
    compose_cache="$GRADLE_USER_HOME/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-compose-compiler-plugin-embeddable/$kotlin_version"
    compose=$(find "$compose_cache" -type f \
        -name "kotlin-compose-compiler-plugin-embeddable-$kotlin_version.jar" -print -quit 2>/dev/null || true)
    if [[ -z "$compose" ]]; then
        echo "Kotlin Compose compiler plugin $kotlin_version was not found in $compose_cache. Set FIELD_COMPOSE_COMPILER_PLUGIN to the matching JAR, or run Gradle once to download it." >&2
        exit 1
    fi
fi
if [[ -z "$compose" || ! -f "$compose" ]]; then
    echo "Set FIELD_COMPOSE_COMPILER_PLUGIN to the Kotlin 2.1.0 Compose compiler plugin JAR." >&2
    exit 1
fi
if [[ ! -x "$kotlinc" ]]; then
    echo "KOTLINC must point to an executable Kotlin 2.1.0 compiler." >&2
    exit 1
fi
base="$ANDROID_HOME/platforms/android-36/android.jar:core/build/classes/kotlin/main:netbox/build/classes/kotlin/main"
# AAPT2 does not run on ARM, so R.java is never generated here. Write a stand-in with the same
# resource names (ids are dummies) so code that uses R.string, R.plurals… still type-checks.
python3 - "$scratch/rsrc/br/com/fieldcompanion" <<'PY'
import sys, re
from pathlib import Path
from xml.etree import ElementTree
out = Path(sys.argv[1]); out.mkdir(parents=True)
kinds = {}
def add(kind, name): kinds.setdefault(kind, set()).add(re.sub(r"[.\-]", "_", name))
for xml in Path("app/src/main/res").glob("values*/*.xml"):
    for e in ElementTree.parse(xml).getroot():
        if "name" in e.attrib:
            add({"string-array": "array", "integer-array": "array"}.get(e.tag, e.tag), e.attrib["name"])
for folder in Path("app/src/main/res").iterdir():
    if folder.is_dir() and not folder.name.startswith("values"):
        for f in folder.iterdir(): add(folder.name.split("-")[0], f.name.split(".")[0])
body = "".join(
    "    public static final class %s {\n%s    }\n" % (k, "".join("        public static final int %s = %d;\n" % (n, 0x7f000000 + i) for i, n in enumerate(sorted(v))))
    for k, v in sorted(kinds.items()))
(out / "R.java").write_text("package br.com.fieldcompanion;\npublic final class R {\n%s}\n" % body)
PY
"$JAVA_HOME/bin/javac" -d "$scratch/R" "$scratch/rsrc/br/com/fieldcompanion/R.java"
base="$base:$scratch/R"

mapfile -t app_sources < <(find app/src/main -name '*.kt')
for variant in debug release; do
    config="app/build/generated/source/buildConfig/$variant/br/com/fieldcompanion/BuildConfig.java"
    "$JAVA_HOME/bin/javac" -d "$scratch/${variant}Config" "$config"
    classpath="$base:$scratch/${variant}Config:$(cat "$scratch/${variant}CompileClasspath")"
    "$kotlinc" -jvm-target 17 -no-stdlib -nowarn -cp "$classpath" \
        -Xplugin="$compose" -d "$scratch/$variant" "${app_sources[@]}"
done
echo COMPILE_OK

mapfile -t test_sources < <(find app/src/androidTest -name '*.kt')
"$kotlinc" -jvm-target 17 -no-stdlib -nowarn "-Xfriend-paths=$scratch/debug" \
    -cp "$base:$scratch/debug:$scratch/debugConfig:core/build/classes/kotlin/testFixtures:$(cat "$scratch/debugCompileClasspath"):$(cat "$scratch/debugAndroidTestCompileClasspath")" \
    -d "$scratch/androidTest" "${test_sources[@]}"
echo ANDROID_TEST_COMPILE_OK
