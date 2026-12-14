#!/bin/bash
# Creates only an app-image from an existing installDist; never invokes Gradle.
set -euo pipefail

fail() {
    printf '%s\n' "$1" >&2
    exit 1
}

[[ $# -ge 1 && $# -le 2 ]] || fail "Использование: $0 ВЕРСИЯ [КАТАЛОГ_JDK_25]"
appVersion=$1
[[ "$appVersion" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "Ожидалась версия вида 0.5.0"
bundleVersion=$appVersion
if [[ "$appVersion" == 0.* ]]; then
    bundleVersion="1.${appVersion#*.}"
fi
[[ "$(/usr/bin/uname -s)" == Darwin ]] || fail "Пакет .app собирается на macOS"
[[ "$(/usr/bin/uname -m)" == arm64 ]] || fail "Эта сборка предназначена для macOS Apple Silicon (arm64)"

projectRoot="$(cd "$(dirname "$0")/.." && pwd)"
jdkRoot=${2:-}
if [[ -z "$jdkRoot" ]]; then
    jdkRoot="$(/usr/libexec/java_home -v 25)" || fail "Для упаковки нужен JDK 25"
fi
[[ -x "$jdkRoot/bin/jpackage" && -x "$jdkRoot/bin/java" ]] || fail "Не найден jpackage в выбранном JDK"
packageVersion="$("$jdkRoot/bin/jpackage" --version)"
[[ "$packageVersion" == 25 || "$packageVersion" == 25.* ]] || fail "Для упаковки нужен jpackage из JDK 25"
jdkArchitecture="$("$jdkRoot/bin/java" -XshowSettings:properties -version 2>&1 \
    | /usr/bin/awk '/^[[:space:]]*os.arch =/ { print $3 }')"
[[ "$jdkArchitecture" == aarch64 || "$jdkArchitecture" == arm64 ]] \
    || fail "JDK должен быть arm64: текущая архитектура — $jdkArchitecture"

inputDirectory="$projectRoot/build/install/catalog/lib"
mainJar="catalog-$appVersion.jar"
[[ -f "$inputDirectory/$mainJar" ]] || fail "Сначала выполните installDist для версии $appVersion"
shopt -s nullglob
for module in base graphics controls; do
    moduleJars=("$inputDirectory"/javafx-"$module"-*-mac-aarch64.jar)
    [[ ${#moduleJars[@]} -eq 1 ]] || fail "Ожидалась одна arm64-библиотека JavaFX: $module"
done

outputDirectory="$projectRoot/build/macos"
applicationName="Каталог"
application="$outputDirectory/$applicationName.app"
mkdir -p "$outputDirectory"
[[ ! -e "$application" && ! -L "$application" || -d "$application" && ! -L "$application" ]] \
    || fail "Неожиданный объект на месте пакета: $application"
staging="$(mktemp -d /private/tmp/catalog-macos-package.XXXXXX)"

cleanup() {
    local result=$?
    if [[ $result -ne 0 && -d "$staging/previous.app" ]]; then
        if [[ -e "$application" ]] && ! mv "$application" "$staging/failed.app"; then
            printf 'Прежний пакет сохранён здесь: %s\n' "$staging/previous.app" >&2
            return 1
        fi
        if ! mv "$staging/previous.app" "$application"; then
            printf 'Не удалось вернуть прежний пакет; он сохранён здесь: %s\n' "$staging/previous.app" >&2
            return 1
        fi
    fi
    rm -rf "$staging"
    return "$result"
}
trap cleanup EXIT

"$jdkRoot/bin/jpackage" \
    --type app-image \
    --name "$applicationName" \
    --app-version "$bundleVersion" \
    --description "Каталог: свойства файлов, анализ размеров и поиск" \
    --input "$inputDirectory" \
    --main-jar "$mainJar" \
    --main-class ru.coursework.catalog.Launcher \
    --dest "$staging" \
    --mac-package-identifier ru.coursework.catalog \
    --mac-package-name "$applicationName" \
    --java-options '--enable-native-access=ALL-UNNAMED'

stagedApplication="$staging/$applicationName.app"
runtime="$stagedApplication/Contents/runtime/Contents/Home"
[[ -x "$stagedApplication/Contents/MacOS/$applicationName" ]] || fail "В пакете нет исполняемого launcher"
[[ -f "$runtime/lib/server/libjvm.dylib" && -f "$runtime/lib/modules" && -f "$runtime/release" ]] \
    || fail "В пакете не найден встроенный Java runtime"
for dependency in "$inputDirectory"/*.jar; do
    /usr/bin/cmp -s "$dependency" "$stagedApplication/Contents/app/${dependency##*/}" \
        || fail "Не совпадает библиотека внутри .app: ${dependency##*/}"
done
/usr/bin/codesign --verify --deep --strict "$stagedApplication"

# Keep the previous working package until jpackage and content checks succeed.
if [[ -d "$application" ]]; then
    mv "$application" "$staging/previous.app"
fi
mv "$stagedApplication" "$application"
# File providers may attach Finder metadata when a new .app enters Documents.
# Only these two attributes of this generated bundle are removed; the source
# JDK, input files and other metadata are left alone. Verification detects an
# unsuccessful cleanup instead of reporting a broken image as ready.
verified=false
for attempt in 1 2 3 4 5; do
    /bin/sleep 0.2
    for attribute in com.apple.FinderInfo com.apple.ResourceFork; do
        /usr/bin/xattr -r -d "$attribute" "$application" 2>/dev/null || true
    done
    if /usr/bin/codesign --verify --deep --strict "$application" 2>"$staging/verification.log"; then
        verified=true
        break
    fi
done
if [[ "$verified" != true ]]; then
    cat "$staging/verification.log" >&2
    fail "Проверка нового пакета не пройдена; прежний пакет будет восстановлен"
fi
printf 'Создан пакет: %s\n' "$application"
printf 'Версия программы: %s; техническая версия пакета macOS: %s\n' "$appVersion" "$bundleVersion"
printf 'Встроенный runtime: JDK %s, %s\n' "$packageVersion" "$jdkArchitecture"
