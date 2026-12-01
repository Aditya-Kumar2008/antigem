package handlers

import (
	"bytes"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// The app's diagnostics for a failed Antigravity voice call: the agy hub's own view of it. The app alone sees only
// how its connection ended (e.g. a bare EOFException); the hub writes why it refused or dropped a call to its log
// ("[voice-direct] /voice/ws rejected: … reason=…", "[voice-rap] …"), and a crash shows in its output.

type hubLogVoiceLines struct {
	File       string   `json:"file"`
	ModifiedMs int64    `json:"modified_ms"`
	Lines      []string `json:"lines"`
}

type hubCloudDiag struct {
	File             string `json:"file,omitempty"`
	ModifiedMs       int64  `json:"modified_ms,omitempty"`
	AuthRefreshed    bool   `json:"auth_refreshed"`
	LocationBlocked  bool   `json:"location_blocked"`
	DetectedLocation string `json:"detected_location,omitempty"`
	ScopeMissing     bool   `json:"scope_missing"`
}

type hubLogEntry struct {
	path string
	mod  int64
}

const (
	hubLogTailBytes   = 4 << 20 // read at most the last 4 MB of a log
	hubLogLineMaxLen  = 1500
	hubLogDefaultTake = 30
)

// AgyHubDiagHandler: GET /api/agy/hub/diag?voice=N → the hub process's state (running, started, last exit, crash
// output, last output lines), Cloud Agents / AICode state from the current hub log, and the last N voice lines of its
// two newest log files (two: when the hub restarted, the failed call is in the older one). Pass voice=0 to skip voice
// log scanning.
func (h *Handler) AgyHubDiagHandler(w http.ResponseWriter, r *http.Request) {
	take := hubLogDefaultTake
	if rawVoice := r.URL.Query().Get("voice"); rawVoice != "" {
		if v, err := strconv.Atoi(rawVoice); err == nil && v >= 0 {
			if v > 200 {
				v = 200
			}
			take = v
		}
	}
	resp := map[string]interface{}{"success": true}
	var startedAtMs int64
	if h.HubManager != nil {
		d := h.HubManager.Diagnostics()
		startedAtMs = d.StartedAtMs
		resp["hub"] = d
		if d.Running && startedAtMs > 0 {
			uptimeMs := time.Now().UnixMilli() - startedAtMs
			if uptimeMs < 0 {
				uptimeMs = 0
			}
			resp["hub_uptime_ms"] = uptimeMs
		}
	}
	appData := ""
	if h.HubManager != nil && h.HubManager.AppDataDir != "" {
		appData = h.HubManager.AppDataDir
	} else if h.Cfg != nil {
		appData = h.Cfg.AppDataDir
	}
	if appData != "" {
		logDir := filepath.Join(appData, "log")
		resp["log_dir"] = logDir
		entries, err := newestHubLogEntries(logDir, 2)
		if err != nil {
			resp["log_error"] = err.Error()
		} else {
			if take > 0 {
				resp["voice_log"] = hubVoiceLogLines(entries, take)
			}
			if len(entries) > 0 {
				resp["cloud"] = hubCloudSummary(entries[0], startedAtMs)
			}
		}
	}
	writeJSON(w, http.StatusOK, resp)
}

func newestHubLogEntries(dir string, limit int) ([]hubLogEntry, error) {
	matches, err := filepath.Glob(filepath.Join(dir, "cli-*.log"))
	if err != nil {
		return nil, err
	}
	var list []hubLogEntry
	for _, p := range matches {
		if fi, err := os.Stat(p); err == nil && !fi.IsDir() {
			list = append(list, hubLogEntry{p, fi.ModTime().UnixMilli()})
		}
	}
	sort.Slice(list, func(i, j int) bool { return list[i].mod > list[j].mod })
	if limit > 0 && len(list) > limit {
		list = list[:limit]
	}
	return list, nil
}

func hubVoiceLogLines(list []hubLogEntry, take int) []hubLogVoiceLines {
	out := []hubLogVoiceLines{}
	for _, e := range list {
		lines, err := readLogTailLines(e.path, hubLogTailBytes)
		var picked []string
		if err != nil {
			picked = []string{"(could not read: " + err.Error() + ")"}
		} else {
			for _, line := range lines {
				if !strings.Contains(line, "[voice") && !strings.Contains(line, "/voice/") {
					continue
				}
				if len(line) > hubLogLineMaxLen {
					line = line[:hubLogLineMaxLen] + "…"
				}
				picked = append(picked, line)
			}
			if len(picked) > take {
				picked = picked[len(picked)-take:]
			}
		}
		out = append(out, hubLogVoiceLines{File: filepath.Base(e.path), ModifiedMs: e.mod, Lines: picked})
	}
	return out
}

func hubCloudSummary(e hubLogEntry, startedAtMs int64) hubCloudDiag {
	// Only inspect the log belonging to the current hub run when its start time is known.
	if startedAtMs > 0 && e.mod+5000 < startedAtMs {
		return hubCloudDiag{}
	}
	out := hubCloudDiag{File: filepath.Base(e.path), ModifiedMs: e.mod}
	lines, err := readLogTailLines(e.path, hubLogTailBytes)
	if err != nil {
		return out
	}
	for _, line := range lines {
		if strings.Contains(line, "Auth succeeded, refreshing features and managers") ||
			strings.Contains(line, "State refresh took ") {
			out.AuthRefreshed = true
		}
		if strings.Contains(line, "LOCATION_NOT_ELIGIBLE") {
			out.LocationBlocked = true
		}
		if idx := strings.Index(line, "Detected location:"); idx >= 0 {
			rest := strings.TrimSpace(line[idx+len("Detected location:"):])
			if fields := strings.Fields(rest); len(fields) > 0 {
				code := strings.Trim(fields[0], ".,;:)]}\"'")
				if code != "" && len(code) <= 12 {
					out.DetectedLocation = code
				}
			}
		}
		if strings.Contains(line, "ACCESS_TOKEN_SCOPE_INSUFFICIENT") {
			out.ScopeMissing = true
		}
	}
	return out
}

func readLogTailLines(path string, maxBytes int64) ([]string, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return nil, err
	}
	start := int64(0)
	if fi.Size() > maxBytes {
		start = fi.Size() - maxBytes
	}
	if _, err := f.Seek(start, io.SeekStart); err != nil {
		return nil, err
	}
	data, err := io.ReadAll(f)
	if err != nil {
		return nil, err
	}
	if start > 0 {
		// the first line was cut by the seek
		if i := bytes.IndexByte(data, '\n'); i >= 0 {
			data = data[i+1:]
		}
	}
	raw := strings.Split(string(data), "\n")
	out := make([]string, 0, len(raw))
	for _, line := range raw {
		out = append(out, strings.TrimRight(line, "\r"))
	}
	return out, nil
}
