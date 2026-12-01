#!/bin/sh
# SPDX-License-Identifier: AGPL-3.0-only
# Save the update bucket's R2 access key (from Cloudflare: R2 > Manage API tokens) in the macOS keychain, service
# bookedos-r2, where bookedos_release.py publish and upload_ota_page.py read it. Never written to a file.
#   sh tools/release/save_r2_keys.sh
printf "\nPaste the Access Key ID, then press Return:\n> "
read -r id
printf "\nPaste the Secret Access Key, then press Return (it stays hidden):\n> "
stty -echo; read -r secret; stty echo; echo
case "$id" in *[!0-9a-f]*|"") echo "\nThat Access Key ID does not look right (32 letters and digits). Run this again."; exit 1;; esac
case "$secret" in *[!0-9a-f]*|"") echo "\nThat Secret Access Key does not look right (64 letters and digits). Run this again."; exit 1;; esac
[ ${#id} -eq 32 ] || { echo "\nThe Access Key ID should be 32 characters, it is ${#id}. Run this again."; exit 1; }
[ ${#secret} -eq 64 ] || { echo "\nThe Secret Access Key should be 64 characters, it is ${#secret}. Run this again."; exit 1; }
security add-generic-password -U -s bookedos-r2 -a access_key_id -w "$id" &&
security add-generic-password -U -s bookedos-r2 -a secret_access_key -w "$secret" &&
echo "\nSaved. You can close this tab."
