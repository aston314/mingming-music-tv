package server

import (
	"net/http"
	"net/url"
	"strings"
)

// Keep the source site's request context on its own API calls. Do not copy
// arbitrary origin/cookie headers from the loopback WebView, change the app
// user agent, or attach this context to media CDN requests.
func (s *Server) applyUpstreamHeaders(req *http.Request) {
	req.Header.Set("User-Agent", "MingmingMusicTV/"+s.cfg.VersionName)
	base, err := url.Parse(s.cfg.Upstream)
	if err != nil || (base.Scheme != "https" && base.Scheme != "http") ||
		!strings.EqualFold(base.Host, req.URL.Host) || base.Scheme != req.URL.Scheme ||
		!strings.HasPrefix(req.URL.Path, "/api/") {
		return
	}
	origin := base.Scheme + "://" + base.Host
	req.Header.Set("Referer", origin+"/")
	if req.Method != http.MethodGet && req.Method != http.MethodHead {
		req.Header.Set("Origin", origin)
	} else {
		req.Header.Del("Origin")
	}
}
