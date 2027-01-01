package server

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
)

func TestUpstreamWebContextRestoresPublicMetadataAndAnonymousPass(t *testing.T) {
	var passes, reads atomic.Int32
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Referer") != "http://"+r.Host+"/" ||
			(r.Method == http.MethodPost && r.Header.Get("Origin") != "http://"+r.Host) ||
			(r.Method == http.MethodGet && r.Header.Get("Origin") != "") {
			w.WriteHeader(http.StatusForbidden)
			_, _ = io.WriteString(w, `{"code":-1,"error":"FORBIDDEN_ORIGIN"}`)
			return
		}
		if !strings.HasPrefix(r.UserAgent(), "MingmingMusicTV/") ||
			strings.Contains(r.Header.Get("Cookie"), "untrusted_browser_cookie") ||
			r.Header.Get("Authorization") != "" {
			t.Error("untrusted headers or unexpected user agent reached public API")
		}
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/api/netease/catalogue", "/api/netease/catplaylists", "/api/netease/search":
			_, _ = io.WriteString(w, `{"code":200,"items":[]}`)
		case "/api/music-pass":
			passes.Add(1)
			issuePass(w, "metadata-pass")
		case "/api/music/search":
			reads.Add(1)
			cookie, err := r.Cookie("mm_pass")
			if err != nil || cookie.Value != "metadata-pass" {
				requirePass(w)
				return
			}
			if r.URL.Query().Get("t") != "" {
				t.Error("unnecessary ticket query, cookie session should suffice")
			}
			_, _ = io.WriteString(w, `{"code":1,"data":[{"id":"synthetic","name":"fixture metadata"}]}`)
		default:
			t.Errorf("unexpected test route %s", r.URL.Path)
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer upstream.Close()
	h := passTestServer(t, upstream.URL)
	for _, path := range []string{"/api/netease/catalogue", "/api/netease/catplaylists?cat=fixture", "/api/netease/search?keyword=fixture"} {
		w := musicRead(h, http.MethodGet, path, "")
		if w.Code != http.StatusOK {
			t.Fatalf("metadata %s: %d %s", path, w.Code, w.Body.String())
		}
	}
	for _, provider := range []string{"wy", "qq", "kg"} {
		w := musicRead(h, http.MethodPost, "/api/music/search", fmt.Sprintf("name=fixture&type=%s&page=1&limit=1&format=1", provider))
		if w.Code != http.StatusOK || !strings.Contains(w.Body.String(), "fixture metadata") {
			t.Fatalf("search %s: %d %s", provider, w.Code, w.Body.String())
		}
	}
	if passes.Load() != 1 || reads.Load() != 4 {
		t.Fatalf("expected one anonymous pass refresh and bounded replay: passes=%d reads=%d", passes.Load(), reads.Load())
	}
}

func TestUpstreamHeadersStayOnConfiguredAPIOrigin(t *testing.T) {
	h := passTestServer(t, "https://example.test")
	for _, target := range []string{"https://cdn.example.test/api/test", "https://example.test/audio.mp3", "http://example.test/api/test"} {
		req, _ := http.NewRequest(http.MethodGet, target, nil)
		h.applyUpstreamHeaders(req)
		if req.Header.Get("Referer") != "" || req.Header.Get("Origin") != "" {
			t.Fatalf("source context escaped its API scope: %s", target)
		}
	}
	req, _ := http.NewRequest(http.MethodPost, "https://example.test/api/music/search?x="+url.QueryEscape("test"), nil)
	h.applyUpstreamHeaders(req)
	if req.Header.Get("Referer") != "https://example.test/" || req.Header.Get("Origin") != "https://example.test" {
		t.Fatal("missing source context for configured API")
	}
}
