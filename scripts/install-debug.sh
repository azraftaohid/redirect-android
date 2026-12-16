#!/usr/bin/env bash
set -euo pipefail

# Debug builds use applicationIdSuffix ".debug", but classes stay in the
# namespace package, so the activity must be fully qualified (".MainActivity"
# would resolve against the suffixed application ID).
NAMESPACE="me.azraftaohid.redirect"
APP_ID="${NAMESPACE}.debug"
MAIN_ACTIVITY="${APP_ID}/${NAMESPACE}.MainActivity"
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"

LAUNCH_APP=true
SKIP_BUILD=false
REQUESTED_SERIAL=""

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Builds the Redroid debug APK, prompts for which connected ADB device to
target (even when only one device is connected), installs the APK, and launches
the app.

Options:
  --no-launch          Install the debug APK without launching the app
  --skip-build         Skip ':app:assembleDebug' and install the existing APK
  -s, --serial SERIAL  Target a specific ADB device serial (still prints device)
  -h, --help           Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --no-launch)
            LAUNCH_APP=false
            shift
            ;;
        --skip-build)
            SKIP_BUILD=true
            shift
            ;;
        -s|--serial)
            if [[ $# -lt 2 || -z "$2" ]]; then
                echo "Error: $1 requires a device serial." >&2
                exit 2
            fi
            REQUESTED_SERIAL="$2"
            shift 2
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Error: Unknown option '$1'." >&2
            usage >&2
            exit 2
            ;;
    esac
done

find_adb() {
    if command -v adb >/dev/null 2>&1; then
        command -v adb
        return 0
    fi

    local candidates=()
    [[ -n "${ANDROID_HOME:-}" ]] && candidates+=("${ANDROID_HOME}/platform-tools/adb")
    [[ -n "${ANDROID_SDK_ROOT:-}" ]] && candidates+=("${ANDROID_SDK_ROOT}/platform-tools/adb")

    if [[ -f "${REPO_ROOT}/local.properties" ]]; then
        local sdk_dir
        sdk_dir="$(awk -F= '/^[[:space:]]*sdk\.dir[[:space:]]*=/{sub(/^[[:space:]]*sdk\.dir[[:space:]]*=[[:space:]]*/, ""); print; exit}' "${REPO_ROOT}/local.properties" | tr -d '\r')"
        sdk_dir="${sdk_dir//\\:/:}"
        sdk_dir="${sdk_dir//\\\\/\\}"
        [[ -n "${sdk_dir}" ]] && candidates+=("${sdk_dir}/platform-tools/adb")
    fi

    candidates+=(
        "${HOME}/Android/Sdk/platform-tools/adb"
        "${HOME}/Library/Android/sdk/platform-tools/adb"
    )

    local candidate
    for candidate in "${candidates[@]}"; do
        if [[ -x "${candidate}" ]]; then
            echo "${candidate}"
            return 0
        fi
    done

    return 1
}

ADB="$(find_adb || true)"
if [[ -z "${ADB}" ]]; then
    echo "Error: Could not find 'adb'. Add Android SDK platform-tools to PATH or set ANDROID_HOME." >&2
    exit 1
fi

describe_device() {
    local serial="$1"
    local details="$2"

    local props manufacturer model android_ver
    props="$("${ADB}" -s "${serial}" shell 'printf "%s|%s|%s" "$(getprop ro.product.manufacturer)" "$(getprop ro.product.model)" "$(getprop ro.build.version.release)"' </dev/null 2>/dev/null | tr -d '\r' || true)"

    IFS='|' read -r manufacturer model android_ver <<< "${props}"

    local display_name=""
    if [[ -n "${model}" ]]; then
        if [[ -n "${manufacturer}" ]]; then
            local lower_mfg lower_model
            lower_mfg="$(printf '%s' "${manufacturer}" | tr '[:upper:]' '[:lower:]')"
            lower_model="$(printf '%s' "${model}" | tr '[:upper:]' '[:lower:]')"
            if [[ "${lower_model}" == "${lower_mfg}"* ]]; then
                display_name="${model}"
            else
                display_name="${manufacturer} ${model}"
            fi
        else
            display_name="${model}"
        fi
    else
        local detail_model=""
        local token
        for token in ${details}; do
            if [[ "${token}" == model:* ]]; then
                detail_model="${token#model:}"
                detail_model="${detail_model//_/ }"
                break
            fi
        done
        display_name="${detail_model:-Unknown device}"
    fi

    if [[ -n "${android_ver}" ]]; then
        printf '%s (Android %s)' "${display_name}" "${android_ver}"
    else
        printf '%s' "${display_name}"
    fi
}

"${ADB}" start-server >/dev/null

DEVICE_SERIALS=()
DEVICE_LABELS=()
UNAVAILABLE_DEVICES=()

while IFS= read -r line <&3; do
    line="${line%$'\r'}"
    [[ -z "${line}" ]] && continue
    [[ "${line}" == "List of devices attached"* ]] && continue
    [[ "${line}" == "*"* ]] && continue

    read -r serial state details <<< "${line}"
    [[ -z "${serial}" || -z "${state}" ]] && continue

    if [[ "${state}" == "device" ]]; then
        DEVICE_SERIALS+=("${serial}")
        DEVICE_LABELS+=("$(describe_device "${serial}" "${details}")")
    else
        UNAVAILABLE_DEVICES+=("${serial}|${state}")
    fi
done 3< <("${ADB}" devices -l)

if [[ ${#UNAVAILABLE_DEVICES[@]} -gt 0 ]]; then
    echo "Unavailable ADB devices:"
    for entry in "${UNAVAILABLE_DEVICES[@]}"; do
        IFS='|' read -r u_serial u_state <<< "${entry}"
        if [[ "${u_state}" == "unauthorized" ]]; then
            echo "  - ${u_serial} (${u_state}) — accept the USB debugging prompt on the device"
        else
            echo "  - ${u_serial} (${u_state})"
        fi
    done
    echo
fi

DEVICE_COUNT=${#DEVICE_SERIALS[@]}
if [[ "${DEVICE_COUNT}" -eq 0 ]]; then
    echo "Error: No ready ADB devices found. Connect a device with USB debugging enabled or start an emulator, then try again." >&2
    exit 1
fi

echo "Connected ADB devices:"
for i in "${!DEVICE_SERIALS[@]}"; do
    printf '  %d) %s  [%s]\n' "$((i + 1))" "${DEVICE_LABELS[i]}" "${DEVICE_SERIALS[i]}"
done
echo

SELECTED_INDEX=-1

if [[ -n "${REQUESTED_SERIAL}" ]]; then
    for i in "${!DEVICE_SERIALS[@]}"; do
        if [[ "${DEVICE_SERIALS[i]}" == "${REQUESTED_SERIAL}" ]]; then
            SELECTED_INDEX="${i}"
            break
        fi
    done
    if [[ "${SELECTED_INDEX}" -lt 0 ]]; then
        echo "Error: Requested device '${REQUESTED_SERIAL}' is not in the ready ADB device list." >&2
        exit 1
    fi
else
    while true; do
        if [[ "${DEVICE_COUNT}" -eq 1 ]]; then
            prompt="Install on device [1] (Enter to confirm, 'q' to cancel): "
        else
            prompt="Select device to install on (1-${DEVICE_COUNT}, or 'q' to cancel): "
        fi

        if ! read -r -p "${prompt}" choice; then
            echo
            echo "Cancelled."
            exit 0
        fi

        case "${choice}" in
            q|Q|n|N)
                echo "Cancelled."
                exit 0
                ;;
            "")
                if [[ "${DEVICE_COUNT}" -eq 1 ]]; then
                    SELECTED_INDEX=0
                    break
                fi
                echo "Please enter a number between 1 and ${DEVICE_COUNT}, or 'q' to cancel."
                ;;
            *)
                if [[ "${choice}" =~ ^[0-9]+$ ]] && (( choice >= 1 && choice <= DEVICE_COUNT )); then
                    SELECTED_INDEX=$((choice - 1))
                    break
                fi
                echo "Invalid selection '${choice}'. Enter a number between 1 and ${DEVICE_COUNT}, or 'q' to cancel."
                ;;
        esac
    done
fi

SELECTED_SERIAL="${DEVICE_SERIALS[SELECTED_INDEX]}"
SELECTED_LABEL="${DEVICE_LABELS[SELECTED_INDEX]}"

echo
echo "Target device: ${SELECTED_LABEL} [${SELECTED_SERIAL}]"

APP_BUILD_DIR=""
if [[ "${SKIP_BUILD}" == false ]]; then
    echo
    echo "==> Building debug APK (:app:assembleDebug)..."
    gradle_log="$(mktemp)"
    trap 'rm -f "${gradle_log}"' EXIT
    "${REPO_ROOT}/gradlew" -p "${REPO_ROOT}" :app:assembleDebug :app:properties --property buildDir 2>&1 | tee "${gradle_log}"
    APP_BUILD_DIR="$(awk '/^buildDir:[[:space:]]*/{sub(/^buildDir:[[:space:]]*/, ""); print; exit}' "${gradle_log}" | tr -d '\r')"
else
    APP_BUILD_DIR="$("${REPO_ROOT}/gradlew" -q -p "${REPO_ROOT}" :app:properties --property buildDir | awk '/^buildDir:[[:space:]]*/{sub(/^buildDir:[[:space:]]*/, ""); print; exit}' | tr -d '\r')"
fi

APP_BUILD_DIR="${APP_BUILD_DIR:-${REPO_ROOT}/app/build}"
APK_PATH="${APP_BUILD_DIR}/outputs/apk/debug/app-debug.apk"

if [[ ! -f "${APK_PATH}" ]]; then
    echo "Error: Debug APK not found at '${APK_PATH}'." >&2
    exit 1
fi

echo
echo "==> Installing debug APK on ${SELECTED_LABEL} [${SELECTED_SERIAL}]..."
"${ADB}" -s "${SELECTED_SERIAL}" install -r "${APK_PATH}"

if [[ "${LAUNCH_APP}" == true ]]; then
    echo
    echo "==> Launching ${MAIN_ACTIVITY} on ${SELECTED_LABEL} [${SELECTED_SERIAL}]..."
    "${ADB}" -s "${SELECTED_SERIAL}" shell am start \
        -a android.intent.action.MAIN \
        -c android.intent.category.LAUNCHER \
        -n "${MAIN_ACTIVITY}" </dev/null
fi

echo
echo "Done."
