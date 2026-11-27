#pragma once
// Small HTTPS helper on esp_http_client + the built-in CA bundle (follows GitHub's redirects).
#include <Arduino.h>

#include <functional>

namespace https {

using ChunkFn = std::function<bool(const uint8_t* data, size_t len)>;  // return false to abort

// Returns the HTTP status (or -1 on transport error). Body is capped at maxLen.
int get(const String& url, String& body, const char* bearer = nullptr, size_t maxLen = 32768);
int postJson(const String& url, const String& json, String& body, const char* bearer = nullptr);
// Streams a 2xx body to onChunk. contentLength is filled when known.
int download(const String& url, const ChunkFn& onChunk, int* contentLength = nullptr);

}  // namespace https
