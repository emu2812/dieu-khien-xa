package main

// Quản lý file từ xa v8: máy điều khiển liệt kê thư mục (ls) và xin tải
// một file (getfile, gửi qua truyền file thường). Chặn các đường dẫn hệ
// thống nhạy cảm và ghi nhật ký mọi yêu cầu.

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

const maxListItems = 500

type listItem struct {
	Name string `json:"name"`
	Dir  bool   `json:"dir"`
	Size int64  `json:"size"`
}

// sensitivePath báo đường dẫn thuộc vùng hệ thống/riêng tư không cho
// liệt kê hay tải từ xa, dù máy điều khiển đã có mã và mật khẩu.
func sensitivePath(path string) bool {
	p := strings.ToLower(filepath.Clean(path))
	p = strings.ReplaceAll(p, "/", `\`)
	blocked := []string{
		`\windows\system32\config`,
		`\windows\system32\drivers\etc`,
		`\system volume information`,
		`\$recycle.bin`,
		`\programdata\microsoft\credentials`,
		`\programdata\microsoft\crypto`,
		`\appdata\roaming\microsoft\credentials`,
		`\appdata\roaming\microsoft\protect`,
		`\appdata\local\microsoft\credentials`,
		`\appdata\local\google\chrome\user data`,
		`\appdata\roaming\mozilla\firefox\profiles`,
		`\appdata\roaming\microsoft\edge\user data`,
		`\appdata\local\microsoft\edge\user data`,
		`\.ssh`,
		`\.gnupg`,
		`\pagefile.sys`,
		`\hiberfil.sys`,
		`\swapfile.sys`,
		`\bootmgr`,
	}
	for _, b := range blocked {
		if strings.Contains(p, b) {
			return true
		}
	}
	// Toàn bộ thư mục Windows: không liệt kê/tải từ xa.
	if windir := os.Getenv("WINDIR"); windir != "" {
		w := strings.ToLower(filepath.Clean(windir))
		if p == w || strings.HasPrefix(p, w+`\`) {
			return true
		}
	}
	return false
}

// resolveRemotePath chuẩn hóa đường dẫn máy điều khiển xin: rỗng thì
// Downloads của người dùng (không có thì thư mục người dùng), tương đối
// thì tính từ thư mục người dùng, chặn UNC và vùng nhạy cảm. Trả đường
// dẫn tuyệt đối đã giải quyết liên kết tượng trưng nếu tồn tại.
func resolveRemotePath(path string) (string, error) {
	home, _ := os.UserHomeDir()
	path = strings.TrimSpace(path)
	if path == "" {
		downloads := filepath.Join(home, "Downloads")
		if info, err := os.Stat(downloads); err == nil && info.IsDir() {
			return downloads, nil
		}
		return home, nil
	}
	if strings.HasPrefix(path, `\\`) || strings.HasPrefix(path, "//") {
		return "", fmt.Errorf("không hỗ trợ đường dẫn mạng UNC")
	}
	if !filepath.IsAbs(path) {
		path = filepath.Join(home, path)
	}
	path = filepath.Clean(path)
	if sensitivePath(path) {
		return "", fmt.Errorf("đường dẫn hệ thống nhạy cảm, không cho truy cập từ xa")
	}
	if resolved, err := filepath.EvalSymlinks(path); err == nil {
		if sensitivePath(resolved) {
			return "", fmt.Errorf("đường dẫn hệ thống nhạy cảm, không cho truy cập từ xa")
		}
		path = resolved
	}
	return path, nil
}

// handleListDir trả {"t":"ls-result","path":...,"parent":...,"items":[...]}
// tối đa 500 mục, thư mục trước rồi tới file, mỗi nhóm theo tên.
func handleListDir(ws *wsConn, path string) {
	dir, err := resolveRemotePath(path)
	reply := map[string]any{"t": "ls-result", "path": dir, "items": []listItem{}}
	if err != nil {
		reply["path"] = path
		reply["error"] = err.Error()
		logSession("ls bị chặn: %q (%v)", path, err)
		msg, _ := json.Marshal(reply)
		_ = ws.writeText(string(msg))
		return
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		reply["error"] = "Không đọc được thư mục: " + err.Error()
		logSession("ls lỗi: %s (%v)", dir, err)
		msg, _ := json.Marshal(reply)
		_ = ws.writeText(string(msg))
		return
	}
	items := make([]listItem, 0, len(entries))
	for _, e := range entries {
		item := listItem{Name: e.Name(), Dir: e.IsDir()}
		if !e.IsDir() {
			if info, ierr := e.Info(); ierr == nil {
				item.Size = info.Size()
			}
		}
		items = append(items, item)
	}
	sort.Slice(items, func(i, j int) bool {
		if items[i].Dir != items[j].Dir {
			return items[i].Dir
		}
		return strings.ToLower(items[i].Name) < strings.ToLower(items[j].Name)
	})
	if len(items) > maxListItems {
		items = items[:maxListItems]
		reply["truncated"] = true
	}
	reply["items"] = items
	if parent := filepath.Dir(dir); parent != dir {
		reply["parent"] = parent
	}
	logSession("ls: %s (%d mục)", dir, len(items))
	msg, _ := json.Marshal(reply)
	_ = ws.writeText(string(msg))
}

// handleGetFile xếp hàng gửi file máy điều khiển xin tải qua truyền file
// thường (nối tiếp, tiến trình, xác nhận như cũ). Chỉ file thường.
func handleGetFile(path string) {
	full, err := resolveRemotePath(path)
	if err != nil {
		fmt.Printf("Máy điều khiển xin tải file bị chặn: %q (%v)\n", path, err)
		logSession("getfile bị chặn: %q (%v)", path, err)
		return
	}
	info, err := os.Stat(full)
	if err != nil || info.IsDir() {
		fmt.Printf("Máy điều khiển xin tải không phải file thường: %s\n", full)
		logSession("getfile không hợp lệ: %s", full)
		return
	}
	fmt.Printf("Máy điều khiển xin tải file: %s (%s)\n", full, humanSize(info.Size()))
	logSession("getfile: %s (%d byte)", full, info.Size())
	select {
	case sendQueue <- full:
	default:
		fmt.Println("Hàng đợi gửi file đầy, bỏ qua yêu cầu tải file.")
		logSession("getfile bỏ qua vì hàng đợi đầy: %s", full)
	}
}
