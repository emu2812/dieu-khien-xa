package main

// Thực thi lệnh điều khiển thật bằng SendInput qua syscall.

import (
	"strings"
	"sync/atomic"
	"time"
	"unicode/utf16"
	"unicode/utf8"
	"unsafe"
)

var procSendInput = user32.NewProc("SendInput")

const (
	inputMouse    = 0
	inputKeyboard = 1

	mouseMove       = 0x0001
	mouseLeftDown   = 0x0002
	mouseLeftUp     = 0x0004
	mouseRightDown  = 0x0008
	mouseRightUp    = 0x0010
	mouseMiddleDown = 0x0020
	mouseMiddleUp   = 0x0040
	mouseWheel      = 0x0800
	mouseHWheel     = 0x1000
	mouseAbsolute   = 0x8000
	mouseVirtualDesk = 0x4000 // tọa độ tuyệt đối trên toàn bộ vùng ảo mọi màn hình

	keyUpFlag    = 0x0002
	keyExtended  = 0x0001
	keyUnicode   = 0x0004
	wheelDelta   = 120
)

// Cấu trúc khớp INPUT/MOUSEINPUT/KEYBDINPUT trên Windows amd64 (INPUT = 40 byte).
type mouseInput struct {
	dx, dy    int32
	mouseData uint32
	flags     uint32
	time      uint32
	extra     uintptr
}
type mouseEvent struct {
	typ uint32
	_   uint32
	mi  mouseInput
}
type keybdInput struct {
	vk    uint16
	scan  uint16
	flags uint32
	time  uint32
	extra uintptr
}
type keyEvent struct {
	typ uint32
	_   uint32
	ki  keybdInput
	_   [8]byte // đệm cho đủ kích thước union của INPUT
}

func sendMouse(dx, dy int32, data, flags uint32) {
	ev := mouseEvent{typ: inputMouse, mi: mouseInput{dx: dx, dy: dy, mouseData: data, flags: flags}}
	procSendInput.Call(1, uintptr(unsafe.Pointer(&ev)), unsafe.Sizeof(ev))
}

func sendKey(vk, scan uint16, flags uint32) {
	ev := keyEvent{typ: inputKeyboard, ki: keybdInput{vk: vk, scan: scan, flags: flags}}
	procSendInput.Call(1, uintptr(unsafe.Pointer(&ev)), unsafe.Sizeof(ev))
}

// inputEvent là một INPUT 40 byte dùng chung cho chuột và phím để gộp
// nhiều sự kiện vào một lần SendInput duy nhất: không ngủ giữa chừng
// (trước đây mỗi lần bấm/phím ngủ 30-40ms ngay trên luồng nhận lệnh,
// làm mọi lệnh sau xếp hàng trễ dần).
type inputEvent struct {
	typ   uint32
	_     uint32
	dx    int32 // chuột: dx; phím: vk (2 byte thấp) + scan (2 byte cao)
	dy    int32 // chuột: dy; phím: flags
	data  uint32
	flags uint32
	time  uint32
	extra uintptr
}

func mouseEv(dx, dy int32, data, flags uint32) inputEvent {
	return inputEvent{typ: inputMouse, dx: dx, dy: dy, data: data, flags: flags}
}

func keyEv(vk, scan uint16, flags uint32) inputEvent {
	return inputEvent{typ: inputKeyboard,
		dx: int32(uint32(vk) | uint32(scan)<<16), dy: int32(flags)}
}

func sendBatch(evs []inputEvent) {
	if len(evs) == 0 {
		return
	}
	procSendInput.Call(uintptr(len(evs)), uintptr(unsafe.Pointer(&evs[0])),
		unsafe.Sizeof(evs[0]))
}

// absXY đổi tọa độ chuẩn hóa 0..1 trên màn hình đang chọn sang tọa độ
// tuyệt đối 0..65535 của SendInput trên vùng ảo mọi màn hình (v7):
// pixel = gốc màn hình chọn + tỉ lệ * kích thước màn hình chọn, rồi
// chuẩn hóa theo vùng ảo (gốc vùng ảo có thể âm với màn hình phụ).
func absXY(x, y float64) (int32, int32) {
	if x < 0 {
		x = 0
	}
	if x > 1 {
		x = 1
	}
	if y < 0 {
		y = 0
	}
	if y > 1 {
		y = 1
	}
	mon := currentMonitor()
	px := float64(mon.left) + x*float64(mon.width()-1)
	py := float64(mon.top) + y*float64(mon.height()-1)
	vx, vy, vw, vh := virtualBounds()
	if vw <= 1 || vh <= 1 {
		return int32(x * 65535), int32(y * 65535)
	}
	dx := int32((px - float64(vx)) * 65535 / float64(vw-1))
	dy := int32((py - float64(vy)) * 65535 / float64(vh-1))
	return dx, dy
}

func mouseMoveTo(x, y float64) {
	dx, dy := absXY(x, y)
	sendMouse(dx, dy, 0, mouseMove|mouseAbsolute|mouseVirtualDesk)
}

func doTap(x, y float64) {
	dx, dy := absXY(x, y)
	sendBatch([]inputEvent{
		mouseEv(dx, dy, 0, mouseMove|mouseAbsolute|mouseVirtualDesk),
		mouseEv(0, 0, 0, mouseLeftDown),
		mouseEv(0, 0, 0, mouseLeftUp),
	})
}

func doDown(x, y float64) {
	dx, dy := absXY(x, y)
	sendBatch([]inputEvent{
		mouseEv(dx, dy, 0, mouseMove|mouseAbsolute|mouseVirtualDesk),
		mouseEv(0, 0, 0, mouseLeftDown),
	})
}

func doMove(x, y float64) { mouseMoveTo(x, y) }

func doUp(x, y float64) {
	dx, dy := absXY(x, y)
	sendBatch([]inputEvent{
		mouseEv(dx, dy, 0, mouseMove|mouseAbsolute|mouseVirtualDesk),
		mouseEv(0, 0, 0, mouseLeftUp),
	})
}

func doSwipe(x1, y1, x2, y2 float64, ms int) {
	if ms <= 0 {
		ms = 300
	}
	if ms > 3000 {
		ms = 3000
	}
	steps := ms / 16
	if steps < 5 {
		steps = 5
	}
	if steps > 120 {
		steps = 120
	}
	doDown(x1, y1)
	stepDur := time.Duration(ms) * time.Millisecond / time.Duration(steps)
	for i := 1; i <= steps; i++ {
		t := float64(i) / float64(steps)
		mouseMoveTo(x1+(x2-x1)*t, y1+(y2-y1)*t)
		time.Sleep(stepDur)
	}
	sendMouse(0, 0, 0, mouseLeftUp)
}

func doButton(b string) {
	switch b {
	case "right":
		sendBatch([]inputEvent{mouseEv(0, 0, 0, mouseRightDown), mouseEv(0, 0, 0, mouseRightUp)})
	case "middle":
		sendBatch([]inputEvent{mouseEv(0, 0, 0, mouseMiddleDown), mouseEv(0, 0, 0, mouseMiddleUp)})
	case "scrollup":
		sendMouse(0, 0, wheelDelta, mouseWheel)
	case "scrolldown":
		sendMouse(0, 0, 0xFFFFFF88, mouseWheel) // -120
	case "scrollleft":
		sendMouse(0, 0, 0xFFFFFF88, mouseHWheel)
	case "scrollright":
		sendMouse(0, 0, wheelDelta, mouseHWheel)
	case "back": // nút Back của điện thoại -> Back trình duyệt trên PC
		pressVK(0xA6) // VK_BROWSER_BACK
	case "home": // -> phím Windows
		pressVK(0x5B) // VK_LWIN
	case "recents": // -> Win+Tab
		comboVK(0x5B, 0x09)
	}
}

var vkMap = map[string]uint16{
	"Enter": 0x0D, "Backspace": 0x08, "Tab": 0x09, "Escape": 0x1B,
	"ArrowUp": 0x26, "ArrowDown": 0x28, "ArrowLeft": 0x25, "ArrowRight": 0x27,
	"Delete": 0x2E, "Home": 0x24, "End": 0x23, "PageUp": 0x21, "PageDown": 0x22,
	"F1": 0x70, "F2": 0x71, "F3": 0x72, "F4": 0x73, "F5": 0x74, "F6": 0x75,
	"F7": 0x76, "F8": 0x77, "F9": 0x78, "F10": 0x79, "F11": 0x7A, "F12": 0x7B,
	"Space": 0x20,
}

// Phím cần cờ EXTENDEDKEY, nếu không Windows hiểu thành phím numpad.
var extendedVK = map[uint16]bool{
	0x25: true, 0x26: true, 0x27: true, 0x28: true, // mũi tên
	0x2E: true, 0x24: true, 0x23: true, 0x21: true, 0x22: true, // Del Home End PgUp PgDn
	0xA6: true, 0x5B: true,
}

func pressVK(vk uint16) {
	var ext uint32
	if extendedVK[vk] {
		ext = keyExtended
	}
	sendBatch([]inputEvent{keyEv(vk, 0, ext), keyEv(vk, 0, ext|keyUpFlag)})
}

func comboVK(mod, vk uint16) {
	var ext uint32
	if extendedVK[mod] {
		ext = keyExtended
	}
	sendBatch([]inputEvent{
		keyEv(mod, 0, ext), keyEv(vk, 0, 0),
		keyEv(vk, 0, keyUpFlag), keyEv(mod, 0, ext|keyUpFlag),
	})
}

func doKey(k string) {
	switch strings.ToLower(k) {
	case "ctrl+c":
		comboVK(0x11, 'C') // VK_CONTROL + C
		return
	case "ctrl+v":
		comboVK(0x11, 'V')
		return
	case "ctrl+a":
		comboVK(0x11, 'A')
		return
	case "ctrl+x":
		comboVK(0x11, 'X')
		return
	case "ctrl+z":
		comboVK(0x11, 'Z')
		return
	case "alt+tab":
		comboVK(0x12, 0x09) // VK_MENU + Tab
		return
	case "win":
		pressVK(0x5B)
		return
	}
	// Tổ hợp tổng quát: ctrl/alt/shift/win + phím (chữ, số, F1-F12, phím đặc biệt),
	// ví dụ ctrl+shift+t, shift+tab, win+d, ctrl+1.
	if strings.Contains(k, "+") {
		parts := strings.Split(strings.ToLower(k), "+")
		var mods []uint16
		ok := true
		for _, part := range parts[:len(parts)-1] {
			switch part {
			case "ctrl":
				mods = append(mods, 0x11)
			case "alt":
				mods = append(mods, 0x12)
			case "shift":
				mods = append(mods, 0x10)
			case "win":
				mods = append(mods, 0x5B)
			default:
				ok = false
			}
		}
		last := parts[len(parts)-1]
		var vk uint16
		if len(last) == 1 && ((last[0] >= 'a' && last[0] <= 'z') || (last[0] >= '0' && last[0] <= '9')) {
			vk = uint16(strings.ToUpper(last)[0])
		} else {
			for name, code := range vkMap {
				if strings.EqualFold(name, last) {
					vk = code
				}
			}
		}
		if ok && vk != 0 && len(mods) > 0 {
			var evs []inputEvent
			for _, m := range mods {
				var ext uint32
				if extendedVK[m] {
					ext = keyExtended
				}
				evs = append(evs, keyEv(m, 0, ext))
			}
			var ext uint32
			if extendedVK[vk] {
				ext = keyExtended
			}
			evs = append(evs, keyEv(vk, 0, ext), keyEv(vk, 0, ext|keyUpFlag))
			for i := len(mods) - 1; i >= 0; i-- {
				var e uint32
				if extendedVK[mods[i]] {
					e = keyExtended
				}
				evs = append(evs, keyEv(mods[i], 0, e|keyUpFlag))
			}
			sendBatch(evs)
			return
		}
	}
	if vk, ok := vkMap[k]; ok {
		pressVK(vk)
	}
}

// doText gõ văn bản Unicode (tiếng Việt có dấu) theo lô SendInput,
// không ngủ từng ký tự; đoạn dài chia lô 256 sự kiện.
func doText(s string) {
	if len(s) > 100*1024 {
		s = s[:100*1024]
		for len(s) > 0 && !utf8.ValidString(s) {
			s = s[:len(s)-1] // không cắt giữa ký tự UTF-8
		}
	}
	evs := make([]inputEvent, 0, 256)
	flush := func() {
		sendBatch(evs)
		evs = evs[:0]
	}
	for _, r := range s {
		switch r {
		case '\r':
			continue
		case '\n':
			evs = append(evs, keyEv(0x0D, 0, 0), keyEv(0x0D, 0, keyUpFlag))
		case '\t':
			evs = append(evs, keyEv(0x09, 0, 0), keyEv(0x09, 0, keyUpFlag))
		default:
			if r < 0x10000 {
				evs = append(evs, keyEv(0, uint16(r), keyUnicode), keyEv(0, uint16(r), keyUnicode|keyUpFlag))
			} else {
				r1, r2 := utf16.EncodeRune(r)
				evs = append(evs,
					keyEv(0, uint16(r1), keyUnicode), keyEv(0, uint16(r1), keyUnicode|keyUpFlag),
					keyEv(0, uint16(r2), keyUnicode), keyEv(0, uint16(r2), keyUnicode|keyUpFlag))
			}
		}
		if len(evs) >= 256 {
			flush()
		}
	}
	flush()
}

// swipeRunning chống hai vuốt chồng nhau làm chuột nhảy loạn.
var swipeRunning atomic.Bool

func doSwipeGuarded(x1, y1, x2, y2 float64, ms int) {
	if !swipeRunning.CompareAndSwap(false, true) {
		return
	}
	defer swipeRunning.Store(false)
	doSwipe(x1, y1, x2, y2, ms)
}
