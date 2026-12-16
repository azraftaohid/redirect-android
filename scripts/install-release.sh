#!/usr/bin/env bash
set -euo pipefail

APP_ID="me.azraftaohid.redirect"
MAIN_ACTIVITY="${APP_ID}/${APP_ID}.MainActivity"
KEY_ALIAS_NAME="key0"
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
KEYSTORE_FILE="${REPO_ROOT}/redirect-release.jks"

INSTALL_APP=true
LAUNCH_APP=true
SKIP_BUILD=false
REQUESTED_SERIAL=""

usage() {
    cat <<EOF
Usage: $(basename "$0") [options]

Builds the signed Redirect release APK, prompts for which connected ADB
device to target (even when only one device is connected), installs the APK,
and launches the app.

Signs with key '${KEY_ALIAS_NAME}' from '$(basename "${KEYSTORE_FILE}")' in the repository root.
The keystore and key passwords are prompted for on every run and are never
written to disk: they are passed to Gradle only through the environment of
that one process, with the Gradle daemon and configuration cache disabled.

Options:
  --no-install         Build the signed APK only; do not select a device
  --no-launch          Install the release APK without launching the app
  --skip-build         Skip ':app:assembleRelease' and install the existing APK
                       (no password prompt)
  -s, --serial SERIAL  Target a specific ADB device serial (still prints device)
  -h, --help           Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --no-install)
            INSTALL_APP=false
            shift
            ;;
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

if [[ "${INSTALL_APP}" == false && "${SKIP_BUILD}" == true ]]; then
    echo "Error: --no-install and --skip-build together leave nothing to do." >&2
    exit 2
fi

find_sdk_dirs() {
    [[ -n "${ANDROID_HOME:-}" ]] && echo "${ANDROID_HOME}"
    [[ -n "${ANDROID_SDK_ROOT:-}" ]] && echo "${ANDROID_SDK_ROOT}"

    if [[ -f "${REPO_ROOT}/local.properties" ]]; then
        local sdk_dir
        sdk_dir="$(awk -F= '/^[[:space:]]*sdk\.dir[[:space:]]*=/{sub(/^[[:space:]]*sdk\.dir[[:space:]]*=[[:space:]]*/, ""); print; exit}' "${REPO_ROOT}/local.properties" | tr -d '\r')"
        sdk_dir="${sdk_dir//\\:/:}"
        sdk_dir="${sdk_dir//\\\\/\\}"
        [[ -n "${sdk_dir}" ]] && echo "${sdk_dir}"
    fi

    echo "${HOME}/Android/Sdk"
    echo "${HOME}/Library/Android/sdk"
}

find_adb() {
    if command -v adb >/dev/null 2>&1; then
        command -v adb
        return 0
    fi

    local sdk_dir
    while IFS= read -r sdk_dir; do
        if [[ -x "${sdk_dir}/platform-tools/adb" ]]; then
            echo "${sdk_dir}/platform-tools/adb"
            return 0
        fi
    done < <(find_sdk_dirs)

    return 1
}

# Newest build-tools apksigner, used only to confirm the APK is signed.
find_apksigner() {
    if command -v apksigner >/dev/null 2>&1; then
        command -v apksigner
        return 0
    fi

    local sdk_dir candidate
    while IFS= read -r sdk_dir; do
        [[ -d "${sdk_dir}/build-tools" ]] || continue
        candidate="$(find "${sdk_dir}/build-tools" -mindepth 2 -maxdepth 2 -name apksigner -type f 2>/dev/null | sort -V | tail -n 1)"
        if [[ -n "${candidate}" && -x "${candidate}" ]]; then
            echo "${candidate}"
            return 0
        fi
    done < <(find_sdk_dirs)

    return 1
}

find_keytool() {
    if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/keytool" ]]; then
        echo "${JAVA_HOME}/bin/keytool"
        return 0
    fi
    if command -v keytool >/dev/null 2>&1; then
        command -v keytool
        return 0
    fi
    return 1
}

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

# Passwords live only in these shell variables (never exported, never logged)
# and are cleared on exit.
STORE_PW=""
KEY_PW=""
GRADLE_LOG=""
cleanup() {
    STORE_PW=""
    KEY_PW=""
    unset STORE_PW KEY_PW
    [[ -n "${GRADLE_LOG}" ]] && rm -f "${GRADLE_LOG}"
    return 0
}
trap cleanup EXIT

# --- Signing credentials (before device selection, so a typo fails fast) ---
if [[ "${SKIP_BUILD}" == false ]]; then
    if [[ ! -f "${KEYSTORE_FILE}" ]]; then
        echo "Error: Keystore not found at '${KEYSTORE_FILE}'." >&2
        exit 1
    fi
    if [[ ! -t 0 ]]; then
        echo "Error: Passwords must be typed at a terminal; stdin is not a TTY." >&2
        exit 1
    fi

    KEYTOOL="$(find_keytool || true)"
    if [[ -z "${KEYTOOL}" ]]; then
        echo "Error: Could not find 'keytool'. Set JAVA_HOME to a JDK." >&2
        exit 1
    fi

    echo "Keystore: ${KEYSTORE_FILE}"
    echo "Key alias: ${KEY_ALIAS_NAME}"
    while true; do
        read -r -s -p "Keystore password: " STORE_PW
        echo
        if [[ -z "${STORE_PW}" ]]; then
            echo "The keystore password cannot be empty."
            continue
        fi
        # -storepass:env reads the password from the environment of this one
        # keytool process, so it never appears in its argument list.
        if KT_STOREPASS="${STORE_PW}" "${KEYTOOL}" -list -keystore "${KEYSTORE_FILE}" \
            -storepass:env KT_STOREPASS -alias "${KEY_ALIAS_NAME}" >/dev/null 2>&1; then
            break
        fi
        echo "Wrong keystore password, or the keystore has no key '${KEY_ALIAS_NAME}'. Try again (Ctrl+C to cancel)."
    done

    read -r -s -p "Key password for '${KEY_ALIAS_NAME}' (Enter to reuse the keystore password): " KEY_PW
    echo
    [[ -z "${KEY_PW}" ]] && KEY_PW="${STORE_PW}"
    echo
fi

# --- Device selection ---
SELECTED_SERIAL=""
SELECTED_LABEL=""
if [[ "${INSTALL_APP}" == true ]]; then
    ADB="$(find_adb || true)"
    if [[ -z "${ADB}" ]]; then
        echo "Error: Could not find 'adb'. Add Android SDK platform-tools to PATH or set ANDROID_HOME." >&2
        exit 1
    fi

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
        echo "(Use --no-install to only build the signed APK.)" >&2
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
fi

# --- Build ---
APP_BUILD_DIR=""
if [[ "${SKIP_BUILD}" == false ]]; then
    echo
    echo "==> Building signed release APK (:app:assembleRelease)..."
    echo "    (No daemon and no configuration cache, so the passwords are not kept"
    echo "    in a long-lived process or in Gradle's on-disk cache; this build is slower.)"
    GRADLE_LOG="$(mktemp)"
    # The signing variables are set only in the environment of this Gradle
    # process (app/build.gradle.kts reads them); nothing else inherits them.
    KEYSTORE_PATH="${KEYSTORE_FILE}" \
        STORE_PASSWORD="${STORE_PW}" \
        KEY_ALIAS="${KEY_ALIAS_NAME}" \
        KEY_PASSWORD="${KEY_PW}" \
        "${REPO_ROOT}/gradlew" -p "${REPO_ROOT}" --no-daemon --no-configuration-cache \
        :app:assembleRelease :app:properties --property buildDir 2>&1 | tee "${GRADLE_LOG}"
    STORE_PW=""
    KEY_PW=""
    APP_BUILD_DIR="$(awk '/^buildDir:[[:space:]]*/{sub(/^buildDir:[[:space:]]*/, ""); print; exit}' "${GRADLE_LOG}" | tr -d '\r')"
else
    APP_BUILD_DIR="$("${REPO_ROOT}/gradlew" -q -p "${REPO_ROOT}" :app:properties --property buildDir | awk '/^buildDir:[[:space:]]*/{sub(/^buildDir:[[:space:]]*/, ""); print; exit}' | tr -d '\r')"
fi

APP_BUILD_DIR="${APP_BUILD_DIR:-${REPO_ROOT}/app/build}"
APK_DIR="${APP_BUILD_DIR}/outputs/apk/release"
APK_PATH="${APK_DIR}/app-release.apk"

if [[ ! -f "${APK_PATH}" ]]; then
    if [[ -f "${APK_DIR}/app-release-unsigned.apk" ]]; then
        echo "Error: Only an unsigned release APK exists at '${APK_DIR}/app-release-unsigned.apk'. Run without --skip-build to sign it." >&2
    else
        echo "Error: Signed release APK not found at '${APK_PATH}'." >&2
    fi
    exit 1
fi

APKSIGNER="$(find_apksigner || true)"
# apksigner is a wrapper that runs 'java' from PATH; prefer the build's JDK.
APKSIGNER_PATH="${PATH}"
[[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]] && APKSIGNER_PATH="${JAVA_HOME}/bin:${PATH}"
if [[ -z "${APKSIGNER}" ]]; then
    echo
    echo "Warning: 'apksigner' not found; skipping signature verification." >&2
elif ! PATH="${APKSIGNER_PATH}" command -v java >/dev/null 2>&1; then
    echo
    echo "Warning: No 'java' for apksigner (set JAVA_HOME); skipping signature verification." >&2
else
    echo
    echo "==> Verifying APK signature..."
    if ! verify_output="$(PATH="${APKSIGNER_PATH}" "${APKSIGNER}" verify --print-certs "${APK_PATH}" 2>&1)"; then
        echo "${verify_output}" >&2
        echo "Error: '${APK_PATH}' failed signature verification." >&2
        exit 1
    fi
    grep -E '^Signer #1 certificate (DN|SHA-256 digest):' <<< "${verify_output}" || true
fi

echo
echo "Signed release APK: ${APK_PATH}"

if [[ "${INSTALL_APP}" == false ]]; then
    echo
    echo "Done."
    exit 0
fi

echo
echo "==> Installing release APK on ${SELECTED_LABEL} [${SELECTED_SERIAL}]..."
if ! "${ADB}" -s "${SELECTED_SERIAL}" install -r "${APK_PATH}"; then
    echo >&2
    echo "Error: Install failed. If the device has ${APP_ID} signed with a different key" >&2
    echo "(INSTALL_FAILED_UPDATE_INCOMPATIBLE), uninstall it first; that deletes its data:" >&2
    echo "  ${ADB} -s ${SELECTED_SERIAL} uninstall ${APP_ID}" >&2
    exit 1
fi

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
