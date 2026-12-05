package api

import (
	"net/http/httptest"
	"testing"
)

func TestClientIP(t *testing.T) {
	cases := []struct {
		name, peer string
		xff        []string
		want       string
	}{
		{"direct, no header", "203.0.113.7:5555", nil, "203.0.113.7"},
		{"public peer cannot fake the header", "203.0.113.7:5555", []string{"1.2.3.4"}, "203.0.113.7"},
		{"caddy on the docker network", "172.18.0.3:40000", []string{"198.51.100.9"}, "198.51.100.9"},
		{"client-typed entries before the proxy's are ignored", "172.18.0.3:40000", []string{"1.2.3.4, 198.51.100.9"}, "198.51.100.9"},
		{"repeated headers: the last one wins", "127.0.0.1:1", []string{"1.2.3.4", "198.51.100.9"}, "198.51.100.9"},
		{"garbage in the header falls back to the peer", "10.0.0.2:1", []string{"not-an-ip"}, "10.0.0.2"},
		{"ipv6 loopback proxy", "[::1]:1", []string{"2001:db8::5"}, "2001:db8::5"},
	}
	for _, c := range cases {
		r := httptest.NewRequest("GET", "/", nil)
		r.RemoteAddr = c.peer
		r.Header.Set("CF-Connecting-IP", "6.6.6.6") // must never be believed
		for _, v := range c.xff {
			r.Header.Add("X-Forwarded-For", v)
		}
		if got := clientIP(r); got != c.want {
			t.Errorf("%s: got %q, want %q", c.name, got, c.want)
		}
	}
}
