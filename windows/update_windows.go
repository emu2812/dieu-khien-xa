package main

// Cập nhật chương trình (giao thức v5): hỏi máy chủ phiên bản mới nhất qua
// GET /api/version, tải exe mới về cạnh exe hiện tại, kiểm tra kích thước +
// chữ ký MZ, rồi nhờ một file .bat chờ tiến trình này thoát để thay exe cũ
// bằng exe mới và khởi động lại. Mọi lỗi đều dừng trước khi động vào exe cũ.

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	urlpkg "net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"
)

// appVersion là phiên bản của bản Windows này; tăng mỗi lần phát hành và
// đồng bộ với version.json trong kho mã (máy chủ đọc file đó trả /api/version).
const appVersion = "11.6"

const versionURL = "https://dieu-khien-xa.nguyenhailinh140101.workers.dev/api/version"

// runningHidden: chương trình đang chạy nền ẩn hay không, để bản mới sau
// cập nhật khởi động lại đúng chế độ đó.
var runningHidden atomic.Bool

// updateInProgress chặn gõ capnhat hai lần cùng lúc.
var updateInProgress atomic.Bool

// latestKnownVersion: bản mới nhất máy chủ báo (rỗng = chưa kiểm tra),
// để nút Cập nhật trên cửa sổ hiện rõ có bản mới.
var latestKnownVersion atomic.Value // string

func setUpdateStatus(msg string) {
	fmt.Println(msg)
	if h := guiStatus.Load(); h != 0 {
		setText(h, msg)
		lastGuiText = ""
	}
}

type versionInfo struct {
	Windows struct {
		Version string `json:"version"`
		URL     string `json:"url"`
	} `json:"windows"`
}

// compareVersions so hai phiên bản dạng số chấm số theo từng đoạn số,
// ví dụ 5.0 < 5.10. Trả -1, 0 hoặc 1.
func compareVersions(a, b string) int {
	pa := strings.Split(strings.TrimSpace(a), ".")
	pb := strings.Split(strings.TrimSpace(b), ".")
	n := len(pa)
	if len(pb) > n {
		n = len(pb)
	}
	for i := 0; i < n; i++ {
		var va, vb int
		if i < len(pa) {
			va, _ = strconv.Atoi(strings.TrimSpace(pa[i]))
		}
		if i < len(pb) {
			vb, _ = strconv.Atoi(strings.TrimSpace(pb[i]))
		}
		if va != vb {
			if va < vb {
				return -1
			}
			return 1
		}
	}
	return 0
}

// validVersionString kiểm tra phiên bản chỉ gồm số và dấu chấm.
func validVersionString(v string) bool {
	if v == "" {
		return false
	}
	for _, part := range strings.Split(v, ".") {
		if part == "" {
			return false
		}
		if _, err := strconv.Atoi(part); err != nil {
			return false
		}
	}
	return true
}

// fetchLatestVersion hỏi máy chủ phiên bản Windows mới nhất + link tải.
func fetchLatestVersion() (version, url string, err error) {
	client := &http.Client{Timeout: 15 * time.Second}
	resp, err := client.Get(versionURL)
	if err != nil {
		return "", "", fmt.Errorf("không gọi được máy chủ kiểm tra phiên bản: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", "", fmt.Errorf("máy chủ kiểm tra phiên bản trả lỗi %s", resp.Status)
	}
	var info versionInfo
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&info); err != nil {
		return "", "", fmt.Errorf("máy chủ trả dữ liệu phiên bản không đọc được: %w", err)
	}
	if !validVersionString(info.Windows.Version) {
		return "", "", fmt.Errorf("máy chủ trả phiên bản không hợp lệ: %q", info.Windows.Version)
	}
	return info.Windows.Version, info.Windows.URL, nil
}

// checkUpdateQuiet tự kiểm tra lặng lẽ lúc mở chương trình, chạy ở luồng nền
// không chặn kết nối. Có bản mới thì in một dòng thông báo (chế độ nền ghi
// vào nhật ký vì stdout đã chuyển sang file log). Lỗi mạng thì im lặng.
func checkUpdateQuiet() {
	latest, _, err := fetchLatestVersion()
	if err != nil {
		return
	}
	latestKnownVersion.Store(latest)
	if compareVersions(latest, appVersion) > 0 {
		fmt.Printf("Có bản mới %s (bản đang chạy %s), bấm Cập nhật để nâng cấp.\n", latest, appVersion)
	}
}

// progressWriter ghi file đồng thời in tiến trình tải.
type progressWriter struct {
	w         io.Writer
	total     int64
	written   int64
	lastPrint int64
}

func (p *progressWriter) Write(b []byte) (int, error) {
	n, err := p.w.Write(b)
	p.written += int64(n)
	if p.written-p.lastPrint >= 256*1024 || (p.total > 0 && p.written >= p.total) {
		p.lastPrint = p.written
		if p.total > 0 {
			fmt.Printf("\rĐang tải bản mới: %.1f / %.1f MB (%d%%)   ",
				float64(p.written)/(1024*1024), float64(p.total)/(1024*1024),
				p.written*100/p.total)
		} else {
			fmt.Printf("\rĐang tải bản mới: %.1f MB   ", float64(p.written)/(1024*1024))
		}
	}
	return n, err
}

// downloadNewExe tải exe mới về file tạm cạnh exe hiện tại và kiểm tra
// kích thước > 1MB cùng 2 byte đầu "MZ". Lỗi thì xóa file tạm, exe cũ
// không bị động vào.
func downloadNewExe(url, tmpPath string) error {
	if !strings.HasPrefix(url, "https://") {
		return fmt.Errorf("link tải bản mới không phải https: %q", url)
	}
	if u, err := urlpkg.Parse(url); err != nil ||
		!(strings.HasSuffix(u.Hostname(), ".workers.dev") ||
			u.Hostname() == "raw.githubusercontent.com" ||
			u.Hostname() == "github.com") {
		return fmt.Errorf("link tải bản mới không thuộc máy chủ tin cậy: %q", url)
	}
	client := &http.Client{Timeout: 5 * time.Minute}
	resp, err := client.Get(url)
	if err != nil {
		return fmt.Errorf("không tải được bản mới: %w", err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("tải bản mới thất bại, máy chủ trả lỗi %s", resp.Status)
	}
	f, err := os.OpenFile(tmpPath, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
	if err != nil {
		return fmt.Errorf("không tạo được file tạm cạnh chương trình (thư mục có ghi được không?): %w", err)
	}
	pw := &progressWriter{w: f, total: resp.ContentLength}
	_, copyErr := io.Copy(pw, io.LimitReader(resp.Body, 200<<20+1))
	closeErr := f.Close()
	fmt.Println()
	if copyErr != nil {
		os.Remove(tmpPath)
		return fmt.Errorf("tải bản mới bị ngắt giữa chừng: %w", copyErr)
	}
	if closeErr != nil {
		os.Remove(tmpPath)
		return fmt.Errorf("ghi file bản mới thất bại: %w", closeErr)
	}
	info, err := os.Stat(tmpPath)
	if err != nil {
		os.Remove(tmpPath)
		return fmt.Errorf("không kiểm tra được file bản mới vừa tải: %w", err)
	}
	if info.Size() > 200<<20 {
		os.Remove(tmpPath)
		return fmt.Errorf("file bản mới lớn bất thường (%d byte), đã hủy cập nhật", info.Size())
	}
	if info.Size() <= 1024*1024 {
		os.Remove(tmpPath)
		return fmt.Errorf("file bản mới quá nhỏ (%d byte, cần hơn 1MB), có thể tải hỏng, đã hủy cập nhật", info.Size())
	}
	head := make([]byte, 1024)
	hf, err := os.Open(tmpPath)
	if err != nil {
		os.Remove(tmpPath)
		return fmt.Errorf("không mở lại được file bản mới để kiểm tra: %w", err)
	}
	nHead, readErr := io.ReadFull(hf, head)
	hf.Close()
	// Kiểm tra MZ + chữ ký PE tại offset trong header DOS.
	peOK := false
	if nHead >= 0x40 && head[0] == 'M' && head[1] == 'Z' {
		peOff := int(head[0x3C]) | int(head[0x3D])<<8 | int(head[0x3E])<<16 | int(head[0x3F])<<24
		if peOff > 0 && peOff+4 <= nHead && string(head[peOff:peOff+4]) == "PE\x00\x00" {
			peOK = true
		}
	}
	if readErr != nil && nHead < 0x40 || !peOK {
		os.Remove(tmpPath)
		return fmt.Errorf("file bản mới không phải chương trình Windows (thiếu chữ ký MZ/PE), đã hủy cập nhật")
	}
	return nil
}

// batchEscape nhân đôi dấu % để đường dẫn nằm đúng trong file .bat.
func batchEscape(s string) string {
	return strings.ReplaceAll(s, "%", "%%")
}

// launchUpdaterBat tạo file .bat chờ tiến trình hiện tại thoát, thay exe cũ
// bằng exe mới, khởi động lại chương trình (giữ chế độ nền nếu đang nền)
// rồi tự xóa. Bat chạy tách khỏi console này để không chết theo khi
// chương trình hiện tại thoát.
func launchUpdaterBat(exePath, tmpPath string) error {
	args := "-console"
	if runningHidden.Load() {
		args = "-nen"
	}
	batPath := filepath.Join(filepath.Dir(exePath), "dieu-khien-xa-capnhat.bat")
	lines := []string{
		"@echo off",
		`set "EXE=` + batchEscape(exePath) + `"`,
		`set "NEW=` + batchEscape(tmpPath) + `"`,
		":wait",
		fmt.Sprintf(`tasklist /FI "PID eq %d" 2>NUL | find /I "%d" >NUL`, os.Getpid(), os.Getpid()),
		"if not errorlevel 1 (",
		"  ping -n 2 127.0.0.1 >NUL",
		"  goto wait",
		")",
		"set /a TRIES=0",
		":replace",
		`move /Y "%NEW%" "%EXE%" >NUL`,
		"if not errorlevel 1 goto done",
		"set /a TRIES+=1",
		"if %TRIES% GEQ 30 goto done",
		"ping -n 2 127.0.0.1 >NUL",
		"goto replace",
		":done",
		`start "" "%EXE%" ` + args,
		`del "%~f0"`,
		"",
	}
	if err := os.WriteFile(batPath, []byte(strings.Join(lines, "\r\n")), 0o644); err != nil {
		return fmt.Errorf("không tạo được file cập nhật cạnh chương trình: %w", err)
	}
	cmd := exec.Command("cmd", "/C", batPath)
	// DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP: bat sống độc lập với
	// console và tiến trình hiện tại sắp thoát.
	cmd.SysProcAttr = &syscall.SysProcAttr{
		HideWindow:    true,
		CreationFlags: 0x00000008 | 0x00000200,
	}
	if err := cmd.Start(); err != nil {
		os.Remove(batPath)
		return fmt.Errorf("không khởi động được trình cập nhật: %w", err)
	}
	return nil
}

// runUpdate thực thi lệnh console "capnhat". Cập nhật thành công thì chương
// trình hiện tại thoát để file .bat thay exe và mở lại bản mới; mọi lỗi đều
// báo rõ và giữ nguyên exe cũ đang chạy.
func runUpdate() {
	if !updateInProgress.CompareAndSwap(false, true) {
		fmt.Println("Đang cập nhật rồi, chờ chút...")
		return
	}
	defer updateInProgress.Store(false)

	setUpdateStatus("Đang kiểm tra bản mới (bản đang chạy "+appVersion+")...")
	latest, url, err := fetchLatestVersion()
	if err != nil {
		setUpdateStatus("Kiểm tra cập nhật thất bại: "+err.Error())
		return
	}
	if compareVersions(latest, appVersion) <= 0 {
		setUpdateStatus("Đã là bản mới nhất ("+appVersion+")")
		return
	}
	if url == "" {
		fmt.Printf("Có bản mới %s nhưng máy chủ không đưa link tải, chưa cập nhật được.\n", latest)
		return
	}
	exePath, err := os.Executable()
	if err != nil {
		fmt.Println("Không xác định được đường dẫn chương trình hiện tại:", err)
		return
	}
	if resolved, err := filepath.EvalSymlinks(exePath); err == nil {
		exePath = resolved
	}
	tmpPath := exePath + ".capnhat.tmp"
	latestKnownVersion.Store(latest)
	setUpdateStatus("Có bản mới "+latest+". Đang tải về...")
	if err := downloadNewExe(url, tmpPath); err != nil {
		setUpdateStatus("Cập nhật thất bại: " + err.Error())
		fmt.Println("Bản cũ vẫn chạy bình thường, không bị ảnh hưởng.")
		return
	}
	if err := launchUpdaterBat(exePath, tmpPath); err != nil {
		os.Remove(tmpPath)
		setUpdateStatus("Cập nhật thất bại: " + err.Error())
		fmt.Println("Bản cũ vẫn chạy bình thường, không bị ảnh hưởng.")
		return
	}
	setUpdateStatus("Đã tải xong bản "+latest+". Đang khởi động lại...")
	os.Exit(0)
}
