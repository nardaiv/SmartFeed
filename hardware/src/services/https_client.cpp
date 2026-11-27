#include "https_client.h"

#include <esp_crt_bundle.h>
#include <esp_http_client.h>

namespace https {

struct Ctx {
  String* body = nullptr;
  size_t maxLen = 0;
  const ChunkFn* onChunk = nullptr;
  bool aborted = false;
};

static esp_err_t onEvent(esp_http_client_event_t* evt) {
  auto* ctx = static_cast<Ctx*>(evt->user_data);
  if (evt->event_id != HTTP_EVENT_ON_DATA || ctx->aborted) return ESP_OK;
  int status = esp_http_client_get_status_code(evt->client);
  if (status < 200 || status >= 300) return ESP_OK;  // skip bodies of redirect responses
  auto* data = static_cast<const uint8_t*>(evt->data);
  if (ctx->onChunk) {
    if (!(*ctx->onChunk)(data, evt->data_len)) ctx->aborted = true;
  } else if (ctx->body && ctx->body->length() + evt->data_len <= ctx->maxLen) {
    ctx->body->concat(reinterpret_cast<const char*>(data), evt->data_len);
  }
  return ESP_OK;
}

static int perform(const String& url, esp_http_client_method_t method, const String* payload, const char* bearer,
                   Ctx& ctx, int* contentLength) {
  esp_http_client_config_t c = {};
  c.url = url.c_str();
  c.method = method;
  c.event_handler = onEvent;
  c.user_data = &ctx;
  c.crt_bundle_attach = esp_crt_bundle_attach;
  c.timeout_ms = 15000;
  c.buffer_size = 4096;
  c.buffer_size_tx = 2048;
  c.max_redirection_count = 5;
  c.user_agent = "petfeeder-firmware/" FW_VERSION;

  esp_http_client_handle_t client = esp_http_client_init(&c);
  if (!client) return -1;
  String auth;
  if (bearer) {
    auth = String("Bearer ") + bearer;
    esp_http_client_set_header(client, "Authorization", auth.c_str());
  }
  if (payload) {
    esp_http_client_set_header(client, "Content-Type", "application/json");
    esp_http_client_set_post_field(client, payload->c_str(), payload->length());
  }
  esp_err_t err = esp_http_client_perform(client);
  int status = err == ESP_OK ? esp_http_client_get_status_code(client) : -1;
  if (contentLength) *contentLength = esp_http_client_get_content_length(client);
  esp_http_client_cleanup(client);
  if (err != ESP_OK) log_e("HTTP %s failed: %s", url.c_str(), esp_err_to_name(err));
  return ctx.aborted ? -2 : status;
}

int get(const String& url, String& body, const char* bearer, size_t maxLen) {
  Ctx ctx;
  ctx.body = &body;
  ctx.maxLen = maxLen;
  return perform(url, HTTP_METHOD_GET, nullptr, bearer, ctx, nullptr);
}

int postJson(const String& url, const String& json, String& body, const char* bearer) {
  Ctx ctx;
  ctx.body = &body;
  ctx.maxLen = 8192;
  return perform(url, HTTP_METHOD_POST, &json, bearer, ctx, nullptr);
}

int download(const String& url, const ChunkFn& onChunk, int* contentLength) {
  Ctx ctx;
  ctx.onChunk = &onChunk;
  return perform(url, HTTP_METHOD_GET, nullptr, nullptr, ctx, contentLength);
}

}  // namespace https
