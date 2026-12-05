#pragma once
// Public key that firmware and web-UI updates must be signed with (plan.md §15 R5).
// Generate the key pair once with:  scripts/gen-signing-key.sh   (it rewrites this file)
// The private key stays OUT of the repository: keep it safe and store it as the GitHub Actions
// secret FW_SIGNING_KEY so release.yml can sign each release.
//
// While this is empty every OTA (Wi-Fi, Bluetooth, manual upload) is refused, unless the build defines
// ALLOW_UNSIGNED_OTA (local development only; never for releases). USB flashing always works.
constexpr const char* OTA_PUBKEY_PEM = "";
