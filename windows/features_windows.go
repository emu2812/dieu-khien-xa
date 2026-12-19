package main

// Tính năng đợt 1 (giao thức v6) phía Windows host: clipboard hai chiều,
// chất lượng hình, chỉ xem/khóa nhập/màn hình đen, lệnh hệ thống, chat,
// hỏi chấp nhận, nhật ký phiên, link kết nối.

import (
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf16"
	"unsafe"
)

var (
	procOpenClipboard    = user32.NewProc("OpenClipboard")
	procCloseClipboard   = user32.NewProc("CloseClipboard")
	procGetClipboardData = user32.NewProc("GetClipboardData")
	procSetClipboardData = user32.NewProc("SetClipboardData")
	procEmptyClipboard   = user32.NewProc("EmptyClipboard")
	procGlobalAlloc      = kernel32.NewProc("GlobalAlloc")
	procGlobalLock       = kernel32.NewProc("GlobalLock")
	procGlobalUnlock     = kernel32.NewProc("GlobalUnlock")
	procGlobalFree       = kernel32.NewProc("GlobalFree")
	procGlobalSize       = kernel32.NewProc("GlobalSize")
	procClipSeqNum       = user32.NewProc("GetClipboardSequenceNumber")
	procBlockInput       = user32.NewProc("BlockInput")
	procLockWorkStation  = user32.NewProc("LockWorkStation")
	procSendMessageW     = user32.NewProc("SendMessageW")
)

const cfUnicodeText = 13

// ---------- trạng thái phiên v6 ----------
var (
	viewOnly  atomic.Bool
	askAccept atomic.Bool
	lockOn    atomic.Bool
	blankOn   atomic.Bool

	qualityMu  sync.Mutex
	qualityMax = maxWidth
	qualityJPG = jpegQuality
	qualityGap = frameGap

	clipMu   sync.Mutex
	lastClip string // nội dung vừa đặt/vừa gửi, chống vòng lặp

	acceptMu      sync.Mutex
	pendingAccept chan bool
)

func setQuality(q string) {
	qualityMu.Lock()
	defer qualityMu.Unlock()
	oldMax, oldJPG := qualityMax, qualityJPG
	switch q {
	case "smooth":
		qualityMax, qualityJPG, qualityGap = 960, 45, 67*time.Millisecond
	case "sharp":
		qualityMax, qualityJPG, qualityGap = 1920, 75, 125*time.Millisecond
	default: // auto
		qualityMax, qualityJPG, qualityGap = maxWidth, jpegQuality, frameGap
	}
	if qualityMax != oldMax || qualityJPG != oldJPG {
		fmt.Printf("Chất lượng hình: %s (bề ngang tối đa %d, JPEG %d).\n", q, qualityMax, qualityJPG)
	}
}

func qualityParams() (int, int, time.Duration) {
	qualityMu.Lock()
	defer qualityMu.Unlock()
	return qualityMax, qualityJPG, qualityGap
}

// Tự động theo mạng: mức 0 = trần viewer yêu cầu, 1..3 giảm dần bề ngang,
// JPEG và fps khi gửi khung chậm (mạng yếu), tăng lại khi gửi nhanh ổn định.
// Không bao giờ vượt trần chất lượng viewer đã chọn.
var (
	adaptMu    sync.Mutex
	adaptLevel int
	adaptGood  int
)

func effectiveQuality() (int, int, time.Duration) {
	maxW, jpg, gap := qualityParams()
	adaptMu.Lock()
	lvl := adaptLevel
	adaptMu.Unlock()
	switch lvl {
	case 1:
		return maxW * 3 / 4, jpg - 8, gap * 3 / 2
	case 2:
		return maxW / 2, jpg - 15, gap * 2
	case 3:
		w := maxW / 3
		if w < 480 {
			w = 480
		}
		j := jpg - 22
		if j < 30 {
			j = 30
		}
		return w, j, gap * 3
	}
	return maxW, jpg, gap
}

// adaptObserve nhận thời gian gửi một khung để chỉnh mức tự động.
func adaptObserve(sendDur time.Duration, frameBytes int) {
	adaptMu.Lock()
	defer adaptMu.Unlock()
	slow := sendDur > 300*time.Millisecond ||
		(frameBytes > 250*1024 && sendDur > 180*time.Millisecond)
	if slow {
		adaptGood = 0
		if adaptLevel < 3 {
			adaptLevel++
		}
		return
	}
	if sendDur < 70*time.Millisecond {
		adaptGood++
		if adaptGood >= 40 && adaptLevel > 0 {
			adaptLevel--
			adaptGood = 0
		}
	} else {
		adaptGood = 0
	}
}

func adaptReset() {
	adaptMu.Lock()
	adaptLevel, adaptGood = 0, 0
	adaptMu.Unlock()
}

func connectLink(code, pass string) string {
	return fmt.Sprintf("https://%s/#code=%s&pass=%s", serverHost, code, pass)
}

// ---------- nhật ký phiên ----------
var sessionLogMu sync.Mutex

func logSession(format string, args ...any) {
	sessionLogMu.Lock()
	defer sessionLogMu.Unlock()
	path := filepath.Join(exeDir(), "dieu-khien-xa-phien.log")
	if info, err := os.Stat(path); err == nil && info.Size() > 1024*1024 {
		_ = os.Rename(path, path+".cu")
	}
	f, err := os.OpenFile(path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		return
	}
	defer f.Close()
	fmt.Fprintf(f, "%s %s\r\n", time.Now().Format("2006-01-02 15:04:05"), fmt.Sprintf(format, args...))
}

// ---------- clipboard ----------
// openClipboardRetry: clipboard hay bị app khác giữ trong chốc lát,
// thử lại vài lần thay vì bỏ cuộc ngay.
func openClipboardRetry() bool {
	for i := 0; i < 5; i++ {
		if r, _, _ := procOpenClipboard.Call(0); r != 0 {
			return true
		}
		time.Sleep(15 * time.Millisecond)
	}
	return false
}

func getClipboardText() (string, bool) {
	if !openClipboardRetry() {
		return "", false
	}
	defer procCloseClipboard.Call()
	h, _, _ := procGetClipboardData.Call(cfUnicodeText)
	if h == 0 {
		return "", false
	}
	p, _, _ := procGlobalLock.Call(h)
	if p == 0 {
		return "", false
	}
	defer procGlobalUnlock.Call(h)
	sz, _, _ := procGlobalSize.Call(h)
	capU := int(sz) / 2
	if capU > 200*1024 {
		capU = 200 * 1024
	}
	u := make([]uint16, 0, capU)
	for i := 0; i < capU; i++ { // không đọc vượt GlobalSize nếu thiếu NUL
		c := *(*uint16)(unsafe.Pointer(p + uintptr(i*2)))
		if c == 0 {
			break
		}
		u = append(u, c)
		if len(u) > 200*1024 {
			break
		}
	}
	return string(utf16.Decode(u)), true
}

func setClipboardText(s string) bool {
	if len(s) > 100*1024 {
		r := []rune(s)
		if len(r) > 100*1024 {
			r = r[:100*1024]
		}
		s = string(r)
	}
	u := utf16.Encode([]rune(s))
	size := uintptr((len(u) + 1) * 2)
	if !openClipboardRetry() {
		return false
	}
	defer procCloseClipboard.Call()
	procEmptyClipboard.Call()
	const gmemMoveable = 0x0002
	h, _, _ := procGlobalAlloc.Call(gmemMoveable, size)
	if h == 0 {
		return false
	}
	p, _, _ := procGlobalLock.Call(h)
	if p == 0 {
		procGlobalFree.Call(h)
		return false
	}
	for i, c := range u {
		*(*uint16)(unsafe.Pointer(p + uintptr(i*2))) = c
	}
	*(*uint16)(unsafe.Pointer(p + uintptr(len(u)*2))) = 0
	procGlobalUnlock.Call(h)
	res, _, _ := procSetClipboardData.Call(cfUnicodeText, h)
	if res == 0 {
		procGlobalFree.Call(h)
		return false
	}
	clipMu.Lock()
	lastClip = s
	clipMu.Unlock()
	return true
}

// watchClipboard: trong lúc có viewer, clipboard máy này đổi thì gửi sang.
func watchClipboard(ws *wsConn, peerOn *atomic.Bool, sessDone <-chan struct{}) {
	var lastSeq uintptr
	t := time.NewTicker(700 * time.Millisecond)
	defer t.Stop()
	for {
		select {
		case <-sessDone:
			return
		case <-t.C:
			if !peerOn.Load() || !canFileClipSys() {
				continue
			}
			// Số thứ tự clipboard không đổi thì khỏi mở đọc gì cả.
			if seq, _, _ := procClipSeqNum.Call(); seq == lastSeq && seq != 0 {
				continue
			} else {
				lastSeq = seq
			}
			s, ok := getClipboardText()
			if !ok || s == "" || len(s) > 100*1024 {
				continue
			}
			clipMu.Lock()
			same := s == lastClip
			if !same {
				lastClip = s
			}
			clipMu.Unlock()
			if same {
				continue
			}
			msg, _ := json.Marshal(map[string]any{"t": "clip", "s": s})
			_ = ws.writeText(string(msg))
		}
	}
}

// ---------- khóa nhập / màn hình đen / hệ thống ----------
func setLockInput(on bool) {
	if !on && !lockOn.Load() {
		return
	}
	var v uintptr
	if on {
		v = 1
	}
	r, _, errno := procBlockInput.Call(v)
	if r == 0 {
		fmt.Printf("Khóa chuột/phím tại máy này không được (BlockInput lỗi %v). Thường do chương trình chưa chạy bằng quyền quản trị (Run as administrator).\n", errno)
		logSession("lockinput %v thất bại: %v", on, errno)
		return
	}
	lockOn.Store(on)
	if on {
		fmt.Println("Đã khóa chuột/phím tại máy này theo yêu cầu máy điều khiển.")
	} else {
		fmt.Println("Đã mở khóa chuột/phím tại máy này.")
	}
}

// setBlank dùng SC_MONITORPOWER tắt màn hình vật lý: người ngồi trước máy
// không thấy gì, trong khi chụp màn hình GDI thường vẫn lấy được hình để
// gửi cho người điều khiển (tùy driver, một số máy hình gửi đi cũng đen).
// Overlay đen thì chắc chắn đen nhưng hình gửi đi cũng đen theo nên không dùng.
func setBlank(on bool) {
	if !on && !blankOn.Load() {
		return
	}
	blankOn.Store(on)
	const (
		hwndBroadcast  = 0xFFFF
		wmSysCommand   = 0x0112
		scMonitorPower = 0xF170
	)
	var param uintptr = 2 // tắt màn hình
	if !on {
		param = uintptr(^uintptr(0)) // -1: bật lại
	}
	procSendMessageW.Call(hwndBroadcast, wmSysCommand, scMonitorPower, param)
	if on {
		fmt.Println("Đã tắt màn hình máy này (riêng tư) theo yêu cầu máy điều khiển.")
	} else {
		fmt.Println("Đã bật lại màn hình máy này.")
	}
}

func doSysCommand(a string) {
	logSession("Lệnh hệ thống từ máy điều khiển: %s", a)
	switch a {
	case "lock":
		fmt.Println("Máy điều khiển yêu cầu khóa máy. Đang khóa...")
		procLockWorkStation.Call()
	case "restart":
		fmt.Println("CẢNH BÁO: máy điều khiển yêu cầu KHỞI ĐỘNG LẠI máy này sau 5 giây (shutdown /r /t 5). Gõ shutdown /a trong cửa sổ lệnh khác để hủy.")
		_ = exec.Command("shutdown", "/r", "/t", "5").Start()
	case "shutdown":
		fmt.Println("CẢNH BÁO: máy điều khiển yêu cầu TẮT máy này sau 5 giây (shutdown /s /t 5). Gõ shutdown /a trong cửa sổ lệnh khác để hủy.")
		_ = exec.Command("shutdown", "/s", "/t", "5").Start()
	case "wake":
		fmt.Println("Nhận lệnh wake: máy đang chạy nên bỏ qua.")
	default:
		fmt.Println("Lệnh hệ thống chưa hiểu:", a)
	}
}

// ---------- hỏi chấp nhận ----------
func resolveAccept(ok bool) bool {
	acceptMu.Lock()
	ch := pendingAccept
	pendingAccept = nil
	acceptMu.Unlock()
	if ch == nil {
		return false
	}
	select {
	case ch <- ok:
		return true
	default:
		return false
	}
}

// waitAccept chờ người dùng gõ dongy/tuchoi. Chạy nền: 30 giây không ai
// trả lời thì tự từ chối. Trả false khi từ chối/hết giờ/máy kia ngắt.
func waitAccept(cancel <-chan struct{}) bool {
	ch := make(chan bool, 1)
	acceptMu.Lock()
	pendingAccept = ch
	acceptMu.Unlock()
	defer func() {
		acceptMu.Lock()
		if pendingAccept == ch {
			pendingAccept = nil
		}
		acceptMu.Unlock()
	}()
	var timeout <-chan time.Time
	if runningHidden.Load() {
		timeout = time.After(30 * time.Second)
	}
	select {
	case ok := <-ch:
		return ok
	case <-timeout:
		fmt.Println("Chạy nền: 30 giây không ai chấp nhận, tự từ chối kết nối.")
		logSession("Hỏi chấp nhận: hết 30 giây chạy nền, tự từ chối")
		return false
	case <-cancel:
		return false
	}
}

