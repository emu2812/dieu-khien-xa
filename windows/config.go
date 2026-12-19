package main

// Cấu hình mã cố định (giao thức v3): lưu mã 6 số + mật khẩu 4-8 số
// trong file dieu-khien-xa.ini cạnh file exe; nếu thư mục đó không ghi
// được (ví dụ exe nằm trong Program Files) thì lưu ở
// %APPDATA%\DieuKhienXa\dieu-khien-xa.ini.

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

const configFileName = "dieu-khien-xa.ini"

type fixedConfig struct {
	code    string
	pass    string
	ask     bool   // hỏi chấp nhận trước khi cho điều khiển (v6)
	profile int32  // hồ sơ quyền host (v11): xem/hotro/toanquyen
	path    string // nơi file cấu hình đang nằm
}

func isDigits(s string) bool {
	if s == "" {
		return false
	}
	for _, r := range s {
		if r < '0' || r > '9' {
			return false
		}
	}
	return true
}

// validFixedCode: mã cố định đúng 6 chữ số.
func validFixedCode(s string) bool { return len(s) == 6 && isDigits(s) }

// validFixedPass: mật khẩu cố định 4-8 chữ số (server chấp nhận 4-8).
func validFixedPass(s string) bool {
	return len(s) >= 4 && len(s) <= 8 && isDigits(s)
}

// exeDir trả thư mục chứa file exe đang chạy (rỗng nếu không xác định được).
func exeDir() string {
	exe, err := os.Executable()
	if err != nil {
		return ""
	}
	if resolved, err := filepath.EvalSymlinks(exe); err == nil {
		exe = resolved
	}
	return filepath.Dir(exe)
}

// configCandidates: các vị trí file cấu hình theo thứ tự ưu tiên.
func configCandidates() []string {
	var out []string
	if dir := exeDir(); dir != "" {
		out = append(out, filepath.Join(dir, configFileName))
	}
	if appData := os.Getenv("APPDATA"); appData != "" {
		out = append(out, filepath.Join(appData, "DieuKhienXa", configFileName))
	}
	return out
}

// loadFixedConfig đọc cấu hình mã cố định nếu có. Trả (nil, nil) khi
// chưa đặt mã cố định; trả lỗi khi file có nhưng nội dung không hợp lệ.
func loadFixedConfig() (*fixedConfig, error) {
	for _, path := range configCandidates() {
		data, err := os.ReadFile(path)
		if err != nil {
			continue // không có file ở vị trí này, thử vị trí tiếp theo
		}
		cfg := &fixedConfig{path: path, profile: profileFull}
		for _, line := range strings.Split(string(data), "\n") {
			line = strings.TrimSpace(line)
			if line == "" || strings.HasPrefix(line, ";") || strings.HasPrefix(line, "#") {
				continue
			}
			key, value, found := strings.Cut(line, "=")
			if !found {
				continue
			}
			switch strings.ToLower(strings.TrimSpace(key)) {
			case "code":
				cfg.code = strings.TrimSpace(value)
			case "pass":
				cfg.pass = unprotectPass(strings.TrimSpace(value))
			case "hoi":
				v := strings.TrimSpace(value)
				cfg.ask = v == "1" || strings.EqualFold(v, "true")
			case "quyen":
				if pr, ok := parseProfile(strings.ToLower(strings.TrimSpace(value))); ok {
					cfg.profile = pr
				}
			}
		}
		if cfg.code == "" && cfg.pass == "" {
			return cfg, nil // chỉ có cài đặt phụ (hoi), chưa đặt mã cố định
		}
		if !validFixedCode(cfg.code) || !validFixedPass(cfg.pass) {
			return nil, fmt.Errorf("file cấu hình %s không hợp lệ (mã phải 6 số, mật khẩu 4-8 số)", path)
		}
		return cfg, nil
	}
	return nil, nil
}

// writeConfigContent ghi cấu hình nguyên tử vào vị trí ghi được đầu tiên.
func writeConfigContent(content string) (string, error) {
	var lastErr error
	for _, path := range configCandidates() {
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			lastErr = err
			continue
		}
		tmp := path + ".tmp"
		if err := os.WriteFile(tmp, []byte(content), 0o600); err != nil {
			lastErr = err
			continue
		}
		if err := os.Rename(tmp, path); err != nil {
			_ = os.Remove(path)
			if err := os.Rename(tmp, path); err != nil {
				lastErr = err
				_ = os.Remove(tmp)
				continue
			}
		}
		return path, nil
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("không xác định được nơi lưu cấu hình")
	}
	return "", lastErr
}

// saveFixedConfig ghi mã cố định; ưu tiên cạnh exe, không ghi được thì
// chuyển sang %APPDATA%\DieuKhienXa. Trả đường dẫn đã lưu.
func saveFixedConfig(code, pass string) (string, error) {
	if !validFixedCode(code) {
		return "", fmt.Errorf("mã cố định phải gồm đúng 6 chữ số")
	}
	if !validFixedPass(pass) {
		return "", fmt.Errorf("mật khẩu cố định phải gồm 4-8 chữ số")
	}
	hoi := "0"
	if askAccept.Load() {
		hoi = "1"
	}
	content := "; Dieu Khien Xa - ma co dinh\r\n" +
		"code=" + code + "\r\n" +
		"pass=" + protectPass(pass) + "\r\n" +
		"hoi=" + hoi + "\r\n" +
		"quyen=" + profileKey(hostProfile.Load()) + "\r\n"
	return writeConfigContent(content)
}

// deleteFixedConfig xóa file cấu hình ở mọi vị trí có thể.
// Trả true nếu có ít nhất một file đã bị xóa.
func deleteFixedConfig() (bool, error) {
	removed := false
	var lastErr error
	for _, path := range configCandidates() {
		data, err := os.ReadFile(path)
		if err != nil {
			if !os.IsNotExist(err) {
				lastErr = err
			}
			continue
		}
		if strings.Contains(string(data), "code=") || strings.Contains(string(data), "pass=") {
			removed = true
		}
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			lastErr = err
		}
	}
	if lastErr != nil {
		return removed, lastErr
	}
	// Giữ cài đặt hỏi chấp nhận + hồ sơ quyền khi tắt mã cố định.
	hoi := "0"
	if askAccept.Load() {
		hoi = "1"
	}
	content := "; Dieu Khien Xa\r\nhoi=" + hoi + "\r\nquyen=" + profileKey(hostProfile.Load()) + "\r\n"
	if _, err := writeConfigContent(content); err != nil {
		return removed, err
	}
	return removed, nil
}

// saveAskConfig lưu cài đặt hỏi chấp nhận, giữ nguyên mã cố định nếu có.
func saveAskConfig(on bool) error {
	code, pass, fixed, _ := snapshotCreds()
	askAccept.Store(on)
	if fixed {
		_, err := saveFixedConfig(code, pass)
		return err
	}
	hoi := "0"
	if on {
		hoi = "1"
	}
	content := "; Dieu Khien Xa\r\nhoi=" + hoi + "\r\nquyen=" + profileKey(hostProfile.Load()) + "\r\n"
	var lastErr error
	for _, path := range configCandidates() {
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			lastErr = err
			continue
		}
		tmp := path + ".tmp"
		if err := os.WriteFile(tmp, []byte(content), 0o600); err != nil {
			lastErr = err
			continue
		}
		if err := os.Rename(tmp, path); err != nil {
			_ = os.Remove(path)
			if err := os.Rename(tmp, path); err != nil {
				lastErr = err
				_ = os.Remove(tmp)
				continue
			}
		}
		return nil
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("không xác định được nơi lưu cấu hình")
	}
	return lastErr
}

// saveProfileConfig lưu hồ sơ quyền host, giữ mã cố định và cài đặt hoi.
func saveProfileConfig(p int32) error {
	hostProfile.Store(p)
	code, pass, fixed, _ := snapshotCreds()
	if fixed {
		_, err := saveFixedConfig(code, pass)
		return err
	}
	hoi := "0"
	if askAccept.Load() {
		hoi = "1"
	}
	content := "; Dieu Khien Xa\r\nhoi=" + hoi + "\r\nquyen=" + profileKey(p) + "\r\n"
	var lastErr error
	for _, path := range configCandidates() {
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			lastErr = err
			continue
		}
		tmp := path + ".tmp"
		if err := os.WriteFile(tmp, []byte(content), 0o600); err != nil {
			lastErr = err
			continue
		}
		if err := os.Rename(tmp, path); err != nil {
			_ = os.Remove(path)
			if err := os.Rename(tmp, path); err != nil {
				lastErr = err
				_ = os.Remove(tmp)
				continue
			}
		}
		return nil
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("không xác định được nơi lưu cấu hình")
	}
	return lastErr
}
