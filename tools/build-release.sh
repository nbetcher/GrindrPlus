#!/usr/bin/env bash
# Builds a release APK signed with your release keystore (Git Bash).
# Asks for the password with a hidden prompt and passes it to Gradle for this one build only,
# through environment variables (the same names the Pebble apps use). The password is never
# written to a file, put on a command line, or printed.
#
#   tools/build-release.sh [keystore-path] [alias]
set -uo pipefail

KEYSTORE="${1:-D:/Documents/Projects/Android Development/general-keystore.jks}"
ALIAS="${2:-key0}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [[ ! -f "$KEYSTORE" ]]; then
  echo "Keystore not found: $KEYSTORE"
  exit 1
fi

IFS= read -r -s -p "Keystore password: " STORE_PW; echo
if [[ -z "$STORE_PW" ]]; then
  echo "No password entered. Nothing was built."
  exit 1
fi
IFS= read -r -s -p "Password for key '$ALIAS' (press Enter if it's the same): " KEY_PW; echo
[[ -z "$KEY_PW" ]] && KEY_PW="$STORE_PW"

# Only lengths are shown, never the password itself.
echo ">> keystore=$KEYSTORE  alias=$ALIAS  store-pw-len=${#STORE_PW}  key-pw-len=${#KEY_PW}"

# This PC's default Java (OpenJ9) has crashed Gradle during packaging with the project's
# 1.5 GB limit, so prefer Android Studio's Java when it's there.
STUDIO_JAVA="C:\\Program Files\\Android\\Android Studio\\jbr"
if [[ -x "/c/Program Files/Android/Android Studio/jbr/bin/java.exe" ]]; then
  export JAVA_HOME="$STUDIO_JAVA"
fi

cd "$REPO" || exit 1
# The process that held the password ends 10 seconds after the build (--no-daemon has hung on this PC).
# Its odd memory size keeps Gradle from using a process left over from another build, which stays for hours.
RELEASE_KEYSTORE_FILE="$KEYSTORE" \
RELEASE_KEYSTORE_ALIAS="$ALIAS" \
RELEASE_KEYSTORE_PASSWORD="$STORE_PW" \
RELEASE_KEY_PASSWORD="$KEY_PW" \
  ./gradlew "-Dorg.gradle.daemon.idletimeout=10000" "-Dorg.gradle.jvmargs=-Xmx4097m -Dfile.encoding=UTF-8" assembleRelease
RC=$?
unset STORE_PW KEY_PW

if [[ $RC -ne 0 ]]; then
  echo "Build failed (exit $RC). A wrong password shows up as 'Keystore was tampered with, or password was incorrect'."
  exit $RC
fi

echo ">> Release APK:"
find "$REPO/app/build/outputs/apk/release" -name '*.apk' 2>/dev/null
