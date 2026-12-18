package main

// Tự chạy khi đăng nhập Windows: ghi/xóa giá trị DieuKhienXa trong
// HKCU\Software\Microsoft\Windows\CurrentVersion\Run bằng reg.exe có sẵn
// của Windows (không cần quyền quản trị, chỉ áp dụng cho người dùng hiện tại).

import (
	"errors"
	"fmt"
	"os"
	"os/exec"
	"strings"
)

const (
	autostartKey   = `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`
	autostartValue = "DieuKhienXa"
)

// autostartEnabled kiểm tra chương trình có đang tự chạy khi đăng nhập không.
func autostartEnabled() (bool, error) {
	out, err := exec.Command("reg", "query", autostartKey, "/v", autostartValue).CombinedOutput()
	if err == nil {
		return true, nil
	}
	var exitErr *exec.ExitError
	if errors.As(err, &exitErr) {
		// reg query trả mã lỗi khi giá trị chưa tồn tại: coi như đang tắt.
		return false, nil
	}
	return false, fmt.Errorf("không chạy được reg.exe: %w (%s)", err, strings.TrimSpace(string(out)))
}

// setAutostart bật hoặc tắt tự chạy khi đăng nhập Windows.
func setAutostart(on bool) error {
	if on {
		exe, err := os.Executable()
		if err != nil {
			return fmt.Errorf("không xác định được đường dẫn chương trình: %w", err)
		}
		// Đặt đường dẫn trong dấu ngoặc kép để thư mục có dấu cách vẫn chạy đúng.
		out, err := exec.Command("reg", "add", autostartKey,
			"/v", autostartValue, "/t", "REG_SZ",
			"/d", `"`+exe+`" -nen`, "/f").CombinedOutput()
		if err != nil {
			return fmt.Errorf("ghi registry thất bại: %v (%s)", err, strings.TrimSpace(string(out)))
		}
		return nil
	}
	out, err := exec.Command("reg", "delete", autostartKey,
		"/v", autostartValue, "/f").CombinedOutput()
	if err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) {
			return nil // giá trị vốn không tồn tại: coi như đã tắt
		}
		return fmt.Errorf("xóa registry thất bại: %v (%s)", err, strings.TrimSpace(string(out)))
	}
	return nil
}

// toggleAutostart đảo trạng thái tự chạy, trả trạng thái mới.
func toggleAutostart() (bool, error) {
	enabled, err := autostartEnabled()
	if err != nil {
		return false, err
	}
	if err := setAutostart(!enabled); err != nil {
		return enabled, err
	}
	return !enabled, nil
}
