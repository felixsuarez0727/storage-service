#!/usr/bin/env bash
set -Eeuo pipefail

BASE_URL="${1:-http://localhost:8080}"
EXPECTED_BYTES=2147483648
TEST_DIRECTORY="$(mktemp -d "${TMPDIR:-/tmp}/storage-service-large-upload.XXXXXX")"
TEST_FILE="$TEST_DIRECTORY/payload-2g.bin"
RESPONSE_FILE="$TEST_DIRECTORY/upload-response.json"
USER_ID="large-upload-test-$(cat /proc/sys/kernel/random/uuid)"
UPLOADED_FILE_ID=""
UPLOAD_VERIFIED=false

cleanup() {
    local exit_code=$?
    local delete_status
    trap - EXIT

    if [[ -n "$UPLOADED_FILE_ID" ]]; then
        if delete_status="$(curl --silent --show-error --output /dev/null --write-out '%{http_code}' \
            --request DELETE "$BASE_URL/api/files/$UPLOADED_FILE_ID" \
            --header "X-User-Id: $USER_ID")" && [[ "$delete_status" == "204" ]]; then
            printf 'Cleanup HTTP status: %s (uploaded test file deleted from the server).\n' "$delete_status"
        else
            printf 'Cleanup HTTP status: %s\n' "${delete_status:-curl failed}" >&2
            printf "Could not delete test file '%s'. Delete it manually using X-User-Id '%s'.\n" \
                "$UPLOADED_FILE_ID" "$USER_ID" >&2
            exit_code=1
        fi
    fi

    rm -f -- "$TEST_FILE" "$RESPONSE_FILE"
    rmdir -- "$TEST_DIRECTORY"

    if [[ "$UPLOAD_VERIFIED" == true && "$exit_code" -eq 0 ]]; then
        printf 'PASS: API accepted and reported exactly %s bytes. Local and server test files were cleaned up.\n' \
            "$EXPECTED_BYTES"
    fi
    exit "$exit_code"
}
trap cleanup EXIT

command -v curl >/dev/null || { printf 'curl is required.\n' >&2; exit 1; }
command -v truncate >/dev/null || { printf 'truncate is required.\n' >&2; exit 1; }
command -v stat >/dev/null || { printf 'stat is required.\n' >&2; exit 1; }
command -v python3 >/dev/null || { printf 'python3 is required to parse the API response.\n' >&2; exit 1; }

truncate -s "$EXPECTED_BYTES" "$TEST_FILE"
actual_bytes="$(stat -c '%s' "$TEST_FILE")"
if [[ "$actual_bytes" != "$EXPECTED_BYTES" ]]; then
    printf 'Generated file has %s bytes; expected %s.\n' "$actual_bytes" "$EXPECTED_BYTES" >&2
    exit 1
fi

printf 'Uploading a sparse test file of %s bytes to %s ...\n' "$EXPECTED_BYTES" "$BASE_URL"
if ! http_status="$(curl --silent --show-error --output "$RESPONSE_FILE" --write-out '%{http_code}' \
    --request POST "$BASE_URL/api/files" \
    --header "X-User-Id: $USER_ID" \
    --form "file=@$TEST_FILE;type=application/octet-stream" \
    --form 'visibility=PRIVATE')"; then
    printf 'curl failed while uploading the test file.\n' >&2
    exit 1
fi

printf 'Upload HTTP status: %s\n' "$http_status"
printf 'Upload response:\n'
if ! python3 -m json.tool "$RESPONSE_FILE"; then
    cat "$RESPONSE_FILE"
fi

if [[ "$http_status" != "201" ]]; then
    printf 'Upload returned HTTP %s.\n' "$http_status" >&2
    exit 1
fi

UPLOADED_FILE_ID="$(python3 -c 'import json,sys; print(json.load(sys.stdin).get("id", ""))' < "$RESPONSE_FILE")"
reported_size="$(python3 -c 'import json,sys; print(json.load(sys.stdin).get("size", ""))' < "$RESPONSE_FILE")"
if [[ -z "$UPLOADED_FILE_ID" ]]; then
    printf 'Upload response did not contain a file ID; server cleanup cannot be confirmed.\n' >&2
    exit 1
fi
if [[ "$reported_size" != "$EXPECTED_BYTES" ]]; then
    printf 'API reported %s bytes; expected %s.\n' "$reported_size" "$EXPECTED_BYTES" >&2
    exit 1
fi

UPLOAD_VERIFIED=true
