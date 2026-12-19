package main

// Giao diện cửa sổ đẹp, cực đơn giản (10.2): trắng sạch, mã thật lớn,
// mật khẩu, trạng thái một dòng, ba nút Sao chép link / Chạy nền /
// Cập nhật. Win32 thuần qua syscall, không thư viện ngoài.
// Console vẫn giữ cho lệnh nâng cao; GUI lỗi thì lùi về console.

import (
	"fmt"
	"os/exec"
	"runtime"
	"strings"
	"sync/atomic"
	"syscall"
	"unsafe"
)

var (
	procCreateFontW   = gdi32.NewProc("CreateFontW")
	procCreateSolidBr = gdi32.NewProc("CreateSolidBrush")
	procSetWindowText = user32.NewProc("SetWindowTextW")
	procSetTimer      = user32.NewProc("SetTimer")
	procInvalidate    = user32.NewProc("InvalidateRect")
	procUpdateWindow  = user32.NewProc("UpdateWindow")
	procLoadCursorW   = user32.NewProc("LoadCursorW")
	procSetBkMode     = gdi32.NewProc("SetBkMode")
	procSetTextColor  = gdi32.NewProc("SetTextColor")
	procGetWindowText = user32.NewProc("GetWindowTextW")
)

const (
	wsOverlapped    = 0x00C80000 // WS_CAPTION|WS_SYSMENU|WS_MINIMIZEBOX: cửa sổ cố định, không kéo giãn/maximize làm lệch bố cục
	wsVisible       = 0x10000000
	wsChild         = 0x40000000
	wsTabStop       = 0x00010000
	ssCenter        = 0x00000001
	bsPushButton    = 0x00000000
	bsDefPushButton = 0x00000001
	wmCommand       = 0x0111
	wmTimer         = 0x0113
	wmClose         = 0x0010
	wmCtlColorStatic = 0x0138
	wmSetFont       = 0x0030
	swShow          = 5
	cwUseDefault    = 0x80000000
	idcArrow        = 32512
	transparentBk   = 1

	btnCopyLink   = 2001
	btnBackground = 2002
	btnUpdate     = 2003
	btnConsole    = 2004
	btnConnectOther = 2005
)

var (
	guiHwnd    atomic.Uintptr
	guiCode    atomic.Uintptr
	guiPass    atomic.Uintptr
	guiStatus  atomic.Uintptr
	guiOtherCode atomic.Uintptr
	guiOtherPass atomic.Uintptr
	guiStarted atomic.Bool
	whiteBrush uintptr
)

func makeFont(size int32, bold bool) uintptr {
	weight := int32(400)
	if bold {
		weight = 700
	}
	face := utf16Ptr("Segoe UI")
	f, _, _ := procCreateFontW.Call(
		uintptr(uint32(-size)), 0, 0, 0, uintptr(uint32(weight)),
		0, 0, 0, 0, 0, 0, 0, 0, uintptr(unsafe.Pointer(face)))
	return f
}

func guiControl(class, text string, style uintptr, x, y, w, h int, id uintptr, font uintptr) uintptr {
	hwnd, _, _ := procCreateWindowExW.Call(0,
		uintptr(unsafe.Pointer(utf16Ptr(class))),
		uintptr(unsafe.Pointer(utf16Ptr(text))),
		style, uintptr(int64(x)), uintptr(int64(y)),
		uintptr(int64(w)), uintptr(int64(h)),
		guiHwnd.Load(), id, 0, 0)
	if hwnd != 0 && font != 0 {
		procSendMessageW.Call(hwnd, wmSetFont, font, 1)
	}
	return hwnd
}

func setText(hwnd uintptr, s string) {
	if hwnd != 0 {
		procSetWindowText.Call(hwnd, uintptr(unsafe.Pointer(utf16Ptr(s))))
	}
}

func getText(hwnd uintptr) string {
	if hwnd == 0 { return "" }
	buf := make([]uint16, 64)
	n, _, _ := procGetWindowText.Call(hwnd, uintptr(unsafe.Pointer(&buf[0])), uintptr(len(buf)))
	if n == 0 { return "" }
	return strings.TrimSpace(syscall.UTF16ToString(buf[:n]))
}
func onlyDigits(s string, min, max int) bool {
	if len(s) < min || len(s) > max { return false }
	for _, c := range s { if c < '0' || c > '9' { return false } }
	return true
}

var lastGuiText string

func guiRefresh() {
	code, pass, fixed, _ := snapshotCreds()
	status := "Đang chờ kết nối"
	if n := curViewers.Load(); n > 0 {
		status = fmt.Sprintf("Đang có %d người kết nối", n)
	}
	kind := "mã ngẫu nhiên"
	if fixed {
		kind = "mã cố định"
	}
	key := code + "|" + pass + "|" + status + "|" + kind
	if key == lastGuiText {
		return
	}
	lastGuiText = key
	setText(guiCode.Load(), code)
	setText(guiPass.Load(), "Mật khẩu  "+pass+"   ·   "+kind)
	setText(guiStatus.Load(), status)
}

func guiWndProc(hwnd, msg, wParam, lParam uintptr) uintptr {
	switch msg {
	case wmCommand:
		switch wParam & 0xFFFF {
		case btnCopyLink:
			code, pass, _, _ := snapshotCreds()
			if setClipboardText(connectLink(code, pass)) {
				setText(guiStatus.Load(), "Đã sao chép link kết nối")
				lastGuiText = ""
			}
		case btnBackground:
			hideGuiToBackground()
		case btnUpdate:
			go runUpdate()
		case btnConsole:
			showConsoleWindow()
		case btnConnectOther:
			code := getText(guiOtherCode.Load())
			pass := getText(guiOtherPass.Load())
			if !onlyDigits(code, 6, 6) || !onlyDigits(pass, 4, 8) {
				setText(guiStatus.Load(), "Nhập mã 6 số và mật khẩu máy kia")
				lastGuiText = ""
				return 0
			}
			_ = exec.Command("rundll32", "url.dll,FileProtocolHandler", connectLink(code, pass)).Start()
			setText(guiStatus.Load(), "Đang mở trang điều khiển máy "+code)
			lastGuiText = ""
		}
		return 0
	case wmTimer:
		guiRefresh()
		return 0
	case wmClose:
		hideGuiToBackground()
		return 0
	case wmCtlColorStatic:
		procSetBkMode.Call(wParam, transparentBk)
		procSetTextColor.Call(wParam, 0x00111111)
		return whiteBrush
	case wmDestroy:
		return 0
	}
	r, _, _ := procDefWindowProcW.Call(hwnd, msg, wParam, lParam)
	return r
}

// hideGuiToBackground ẩn cửa sổ + console, chương trình vẫn chạy nền
// với biểu tượng khay hệ thống.
func hideGuiToBackground() {
	if h := guiHwnd.Load(); h != 0 {
		procShowWindow.Call(h, swHide)
	}
	openLogFile()
	hideConsole()
	runningHidden.Store(true)
	trayBalloon("Điều Khiển Xa", "Đang chạy nền, vẫn chờ kết nối. Nhấp đúp biểu tượng để mở lại.")
}

// showGuiWindow hiện lại cửa sổ đẹp (từ khay hệ thống).
func showGuiWindow() {
	if h := guiHwnd.Load(); h != 0 {
		procShowWindow.Call(h, swShow)
		procSetForegroundWin.Call(h)
		runningHidden.Store(false)
		lastGuiText = ""
		guiRefresh()
		return
	}
	showConsoleWindow()
}

// startGui tạo cửa sổ trên luồng riêng; trả false nếu lỗi để main
// lùi về console như cũ.
func startGui() bool {
	if !guiStarted.CompareAndSwap(false, true) {
		return guiHwnd.Load() != 0
	}
	ready := make(chan bool, 1)
	go func() {
		runtime.LockOSThread()
		defer runtime.UnlockOSThread()
		whiteBrush, _, _ = procCreateSolidBr.Call(0x00FFFFFF)
		className := utf16Ptr("DieuKhienXaGui")
		cursor, _, _ := procLoadCursorW.Call(0, idcArrow)
		wc := wndClass{
			style:         0x0003, // CS_HREDRAW | CS_VREDRAW
			lpfnWndProc:   syscall.NewCallback(guiWndProc),
			hCursor:       cursor,
			hbrBackground: whiteBrush,
			lpszClassName: className,
		}
		if r, _, _ := procRegisterClassW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
			ready <- false
			return
		}
		// Căn giữa màn hình chính thay vì vị trí mặc định của Windows.
		sw, sh := primaryScreenSize()
		winX, winY := (sw-440)/2, (sh-700)/2
		if winX < 0 {
			winX = 0
		}
		if winY < 0 {
			winY = 0
		}
		hwnd, _, _ := procCreateWindowExW.Call(0,
			uintptr(unsafe.Pointer(className)),
			uintptr(unsafe.Pointer(utf16Ptr("Điều Khiển Xa"))),
			wsOverlapped|wsVisible,
			uintptr(int64(winX)), uintptr(int64(winY)), 440, 700, 0, 0, 0, 0)
		if hwnd == 0 {
			ready <- false
			return
		}
		guiHwnd.Store(hwnd)
		titleFont := makeFont(22, true)
		codeFont := makeFont(64, true)
		passFont := makeFont(24, false)
		smallFont := makeFont(16, false)
		btnFont := makeFont(17, false)

		guiControl("STATIC", "Điều Khiển Xa", wsChild|wsVisible|ssCenter, 20, 36, 384, 36, 0, titleFont)
		guiControl("STATIC", "Máy của tôi", wsChild|wsVisible|ssCenter, 20, 86, 384, 24, 0, smallFont)
		initCode, _, _, _ := snapshotCreds()
		guiCode.Store(guiControl("STATIC", initCode, wsChild|wsVisible|ssCenter, 20, 126, 384, 84, 0, codeFont))
		guiPass.Store(guiControl("STATIC", "", wsChild|wsVisible|ssCenter, 20, 222, 384, 36, 0, passFont))
		guiStatus.Store(guiControl("STATIC", "Đang chờ kết nối", wsChild|wsVisible|ssCenter, 20, 272, 384, 26, 0, smallFont))
		guiControl("BUTTON", "Sao chép link", wsChild|wsVisible|wsTabStop|bsDefPushButton, 52, 330, 320, 48, btnCopyLink, btnFont)
		guiControl("BUTTON", "Chạy nền", wsChild|wsVisible|wsTabStop|bsPushButton, 52, 390, 152, 44, btnBackground, btnFont)
		guiControl("BUTTON", "Cập nhật", wsChild|wsVisible|wsTabStop|bsPushButton, 220, 390, 152, 44, btnUpdate, btnFont)
		guiControl("BUTTON", "Lệnh nâng cao", wsChild|wsVisible|wsTabStop|bsPushButton, 52, 446, 320, 36, btnConsole, smallFont)
		guiControl("STATIC", "Điều khiển máy khác", wsChild|wsVisible|ssCenter, 20, 500, 384, 24, 0, smallFont)
		guiControl("STATIC", "Mã máy kia", wsChild|wsVisible|ssCenter, 52, 532, 152, 20, 0, smallFont)
		guiControl("STATIC", "Mật khẩu", wsChild|wsVisible|ssCenter, 220, 532, 152, 20, 0, smallFont)
		guiOtherCode.Store(guiControl("EDIT", "", wsChild|wsVisible|wsTabStop|0x00000001|0x00800000, 52, 554, 152, 40, 0, passFont))
		guiOtherPass.Store(guiControl("EDIT", "", wsChild|wsVisible|wsTabStop|0x00000001|0x00800000, 220, 554, 152, 40, 0, passFont))
		guiControl("BUTTON", "Kết nối máy kia", wsChild|wsVisible|wsTabStop|bsPushButton, 52, 606, 320, 44, btnConnectOther, btnFont)
		guiRefresh()
		procSetTimer.Call(hwnd, 1, 500, 0)
		procUpdateWindow.Call(hwnd)
		ready <- true
		var m msgWin
		for {
			r, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
			if int32(r) <= 0 {
				break
			}
			procTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
			procDispatchMessageW.Call(uintptr(unsafe.Pointer(&m)))
		}
	}()
	return <-ready
}
