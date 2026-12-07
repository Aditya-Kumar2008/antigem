// Package openhands runs an OpenHands agent server (Python, from the
// openhands-agent-server package) and proxies the app's requests to it.
//
// The server is started on loopback in the environment the bridge runs in (the
// Termux proot Ubuntu, or the phone's own Ubuntu chroot) and is reached only
// through this manager, so the app keeps one base URL and the session key never
// leaves the device.
package openhands

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const (
	host = "127.0.0.1"
	port = "8790"
)

// Manager owns the agent server process and proxies /api/openhands/* to it.
type Manager struct {
	homeDir      string
	workspaceDir string
	binPath      string

	mu             sync.Mutex
	cmd            *exec.Cmd
	proxy          *httputil.ReverseProxy
	key            string
	installedCache *bool
}

func NewManager(homeDir, workspaceDir, binPath string) *Manager {
	target, _ := url.Parse("http://" + host + ":" + port)
	m := &Manager{
		homeDir:      homeDir,
		workspaceDir: workspaceDir,
		binPath:      binPath,
		key:          loadOrCreateSecret(homeDir, "session.key"),
	}
	m.proxy = &httputil.ReverseProxy{
		Director: func(r *http.Request) {
			r.URL.Scheme = target.Scheme
			r.URL.Host = target.Host
			rest := strings.TrimPrefix(r.URL.Path, "/api/openhands")
			// Every agent-server route lives under /api; /health is the one at the root.
			if rest == "/health" || rest == "/ready" || rest == "/alive" {
				r.URL.Path = rest
			} else {
				r.URL.Path = "/api" + rest
			}
			if r.URL.Path == "" {
				r.URL.Path = "/"
			}
			r.Host = target.Host
			r.Header.Set("X-Session-API-Key", m.key)
		},
		ErrorHandler: func(w http.ResponseWriter, _ *http.Request, err error) {
			writeJSON(w, http.StatusBadGateway, map[string]any{
				"success": false,
				"error":   "OpenHands agent server is not reachable: " + err.Error(),
			})
		},
	}
	return m
}

func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	switch {
	case r.URL.Path == "/api/openhands/status":
		m.status(w)
	case r.URL.Path == "/api/openhands/start" && r.Method == http.MethodPost:
		m.startOrReport(w)
	case r.URL.Path == "/api/openhands/stop" && r.Method == http.MethodPost:
		m.stop()
		writeJSON(w, http.StatusOK, map[string]any{"success": true})
	default:
		m.proxy.ServeHTTP(w, r)
	}
}

func (m *Manager) status(w http.ResponseWriter) {
	writeJSON(w, http.StatusOK, map[string]any{
		"success":   true,
		"installed": m.installed(),
		"running":   m.healthy(),
		"base_url":  "/api/openhands",
	})
}

func (m *Manager) startOrReport(w http.ResponseWriter) {
	if m.healthy() {
		writeJSON(w, http.StatusOK, map[string]any{"success": true, "running": true})
		return
	}
	if err := m.start(); err != nil {
		writeJSON(w, http.StatusBadGateway, map[string]any{"success": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"success": true, "running": true})
}

func (m *Manager) start() error {
	m.mu.Lock()
	defer m.mu.Unlock()

	cmd := exec.Command(m.python(), "-m", "openhands.agent_server", "--host", host, "--port", port)
	cmd.Dir = m.workspaceDir
	cmd.Env = append(os.Environ(),
		"HOME="+m.homeDir,
		"OH_SESSION_API_KEYS_0="+m.key,
		"OH_SECRET_KEY="+loadOrCreateSecret(m.homeDir, "secret.key"),
	)
	if err := cmd.Start(); err != nil {
		return errors.New("cannot start the OpenHands agent server: " + err.Error())
	}
	m.cmd = cmd

	go func() {
		_ = cmd.Wait()
		m.mu.Lock()
		if m.cmd == cmd {
			m.cmd = nil
		}
		m.mu.Unlock()
	}()

	deadline := time.Now().Add(60 * time.Second)
	for time.Now().Before(deadline) {
		if m.healthy() {
			return nil
		}
		time.Sleep(500 * time.Millisecond)
	}
	return errors.New("the OpenHands agent server did not become ready in 60s")
}

func (m *Manager) stop() {
	m.mu.Lock()
	cmd := m.cmd
	m.cmd = nil
	m.mu.Unlock()
	if cmd != nil && cmd.Process != nil {
		_ = cmd.Process.Kill()
		_, _ = cmd.Process.Wait()
	}
}

// installed reports whether the package can be imported, without starting the
// server. The answer is cached: the installed packages do not change while the
// bridge runs.
func (m *Manager) installed() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.installedCache != nil {
		return *m.installedCache
	}
	ok := exec.Command(m.python(), "-c", "import openhands.agent_server").Run() == nil
	m.installedCache = &ok
	return ok
}

func (m *Manager) healthy() bool {
	client := &http.Client{Timeout: 2 * time.Second}
	resp, err := client.Get("http://" + host + ":" + port + "/health")
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	return resp.StatusCode < 500
}

func (m *Manager) python() string {
	if m.binPath != "" {
		return m.binPath
	}
	return "python3"
}

// loadOrCreateSecret keeps a stable value in the bridge home: OH_SECRET_KEY must
// not change between runs, or stored LLM keys can no longer be decrypted.
func loadOrCreateSecret(homeDir, name string) string {
	path := filepath.Join(homeDir, ".openhands", name)
	if b, err := os.ReadFile(path); err == nil {
		if value := strings.TrimSpace(string(b)); value != "" {
			return value
		}
	}
	buf := make([]byte, 32)
	if _, err := rand.Read(buf); err != nil {
		return ""
	}
	value := hex.EncodeToString(buf)
	_ = os.MkdirAll(filepath.Dir(path), 0o700)
	_ = os.WriteFile(path, []byte(value), 0o600)
	return value
}

func writeJSON(w http.ResponseWriter, code int, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(body)
}
