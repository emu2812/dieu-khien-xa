package main

// Khay hệ thống Windows (giao thức v7, bổ sung v9): biểu tượng cạnh đồng
// hồ bằng Shell_NotifyIcon, menu chuột phải xem/sao chép mã, tạo link hỗ
// trợ một lần, mở cửa sổ lệnh,
// bật/tắt tự chạy, cập nhật, thoát; nhấp đúp mở cửa sổ; bong bóng
// thông báo khi có người kết nối / nhận file xong.
// Hiện icon cả chế độ nền lẫn chế độ console.

import (
	"fmt"
	"os"
	"runtime"
	"sync"
	"sync/atomic"
	"syscall"
	"unicode/utf16"
	"unsafe"
)

var (
	shell32              = syscall.NewLazyDLL("shell32.dll")
	procShellNotifyIconW = shell32.NewProc("Shell_NotifyIconW")
	procRegisterClassW   = user32.NewProc("RegisterClassW")
	procCreateWindowExW  = user32.NewProc("CreateWindowExW")
	procDefWindowProcW   = user32.NewProc("DefWindowProcW")
	procGetMessageW      = user32.NewProc("GetMessageW")
	procTranslateMessage = user32.NewProc("TranslateMessage")
	procDispatchMessageW = user32.NewProc("DispatchMessageW")
	procLoadIconW        = user32.NewProc("LoadIconW")
	procCreatePopupMenu  = user32.NewProc("CreatePopupMenu")
	procAppendMenuW      = user32.NewProc("AppendMenuW")
	procTrackPopupMenu   = user32.NewProc("TrackPopupMenu")
	procDestroyMenu      = user32.NewProc("DestroyMenu")
	procGetCursorPos     = user32.NewProc("GetCursorPos")
	procSetForegroundWin = user32.NewProc("SetForegroundWindow")
	procRegisterWindowMsg = user32.NewProc("RegisterWindowMessageW")
	procPostMessageW     = user32.NewProc("PostMessageW")
)

const (
	nimAdd    = 0x00000000
	nimModify = 0x00000001
	nimDelete = 0x00000002

	nifMessage = 0x00000001
	nifIcon    = 0x00000002
	nifTip     = 0x00000004
	nifInfo    = 0x00000010

	niifInfo = 0x00000001

	wmUser        = 0x0400
	wmTrayIcon    = wmUser + 1
	wmLButtonDbl  = 0x0203
	wmRButtonUp   = 0x0205
	wmContextMenu = 0x007B
	wmDestroy     = 0x0002

	mfString    = 0x00000000
	mfSeparator = 0x00000800
	mfChecked   = 0x00000008
	mfGrayed    = 0x00000001

	tpmRightButton = 0x0002
	tpmReturnCmd   = 0x0100

	idiApplication = 32512

	menuCopyCode  = 1001
	menuOpenWin   = 1002
	menuAutostart = 1003
	menuUpdate    = 1004
	menuExit      = 1005
	menuInvite    = 1006
)

// notifyIconData khớp NOTIFYICONDATAW.
type notifyIconData struct {
	cbSize           uint32
	hWnd             uintptr
	uID              uint32
	uFlags           uint32
	uCallbackMessage uint32
	hIcon            uintptr
	szTip            [128]uint16
	dwState          uint32
	dwStateMask      uint32
	szInfo           [256]uint16
	uTimeout         uint32
	szInfoTitle      [64]uint16
	dwInfoFlags      uint32
	guidItem         [16]byte
	hBalloonIcon     uintptr
}

type wndClass struct {
	style      uint32
	lpfnWndProc uintptr
	cbClsExtra int32
	cbWndExtra int32
	hInstance  uintptr
	hIcon      uintptr
	hCursor    uintptr
	hbrBackground uintptr
	lpszMenuName  *uint16
	lpszClassName *uint16
}

type msgWin struct {
	hWnd    uintptr
	message uint32
	wParam  uintptr
	lParam  uintptr
	time    uint32
	ptX     int32
	ptY     int32
}

type pointWin struct{ x, y int32 }

var (
	trayHwnd       atomic.Uintptr
	taskbarCreated atomic.Uint32
	consoleStarted atomic.Bool
	trayOnce       sync.Once
)

func utf16Ptr(s string) *uint16 {
	p, _ := syscall.UTF16PtrFromString(s)
	return p
}

func copyUTF16(dst []uint16, s string) {
	u := utf16.Encode([]rune(s))
	n := len(u)
	if n > len(dst)-1 {
		n = len(dst) - 1
	}
	copy(dst, u[:n])
	dst[n] = 0
}

func trayData(flags uint32) notifyIconData {
	nid := notifyIconData{
		hWnd:             trayHwnd.Load(),
		uID:              1,
		uFlags:           flags,
		uCallbackMessage: wmTrayIcon,
	}
	nid.cbSize = uint32(unsafe.Sizeof(nid))
	return nid
}

func trayAddIcon() {
	hIcon, _, _ := procLoadIconW.Call(0, idiApplication)
	nid := trayData(nifMessage | nifIcon | nifTip)
	nid.hIcon = hIcon
	code, _, _, _ := snapshotCreds()
	copyUTF16(nid.szTip[:], "Điều Khiển Xa — mã "+code)
	procShellNotifyIconW.Call(nimAdd, uintptr(unsafe.Pointer(&nid)))
}

func trayRemoveIcon() {
	if trayHwnd.Load() == 0 {
		return
	}
	nid := trayData(0)
	procShellNotifyIconW.Call(nimDelete, uintptr(unsafe.Pointer(&nid)))
}

// trayBalloon hiện bong bóng thông báo ở khay hệ thống.
func trayBalloon(title, text string) {
	if trayHwnd.Load() == 0 {
		return
	}
	nid := trayData(nifInfo)
	copyUTF16(nid.szInfoTitle[:], title)
	copyUTF16(nid.szInfo[:], text)
	nid.dwInfoFlags = niifInfo
	procShellNotifyIconW.Call(nimModify, uintptr(unsafe.Pointer(&nid)))
}

// showConsoleWindow hiện lại cửa sổ lệnh từ chế độ nền và nối lại
// stdin/stdout vào console để gõ lệnh được.
func showConsoleWindow() {
	hwnd, _, _ := procGetConsoleW.Call()
	if hwnd != 0 {
		procShowWindow.Call(hwnd, 5) // SW_SHOW
		procSetForegroundWin.Call(hwnd)
	}
	if runningHidden.Load() {
		if out, err := os.OpenFile("CONOUT$", os.O_WRONLY, 0); err == nil {
			os.Stdout = out
			os.Stderr = out
		}
		if in, err := os.OpenFile("CONIN$", os.O_RDONLY, 0); err == nil {
			os.Stdin = in
		}
		runningHidden.Store(false)
		fmt.Println("Đã mở cửa sổ lệnh từ khay hệ thống. Gõ help để xem lệnh, nen để ẩn lại.")
	}
	if consoleStarted.CompareAndSwap(false, true) {
		go consoleCommands()
	}
}

func trayMenu() {
	code, pass, _, _ := snapshotCreds()
	menu, _, _ := procCreatePopupMenu.Call()
	if menu == 0 {
		return
	}
	defer procDestroyMenu.Call(menu)
	appendItem := func(flags, id uintptr, text string) {
		procAppendMenuW.Call(menu, flags, id, uintptr(unsafe.Pointer(utf16Ptr(text))))
	}
	appendItem(mfString, menuCopyCode, fmt.Sprintf("Mã: %s · Mật khẩu: %s (bấm để sao chép)", code, pass))
	appendItem(mfSeparator, 0, "")
	appendItem(mfString, menuInvite, "Tạo link hỗ trợ một lần (sao chép để gửi)")
	appendItem(mfString, menuOpenWin, "Mở cửa sổ Điều Khiển Xa")
	autoFlags := uintptr(mfString)
	if enabled, err := autostartEnabled(); err == nil && enabled {
		autoFlags |= mfChecked
	}
	appendItem(autoFlags, menuAutostart, "Tự chạy khi đăng nhập Windows")
	appendItem(mfString, menuUpdate, "Kiểm tra cập nhật")
	appendItem(mfSeparator, 0, "")
	appendItem(mfString, menuExit, "Thoát")

	var pt pointWin
	procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	procSetForegroundWin.Call(trayHwnd.Load())
	cmd, _, _ := procTrackPopupMenu.Call(menu, tpmRightButton|tpmReturnCmd,
		uintptr(int64(pt.x)), uintptr(int64(pt.y)), 0, trayHwnd.Load(), 0)
	// Cần post một tin rỗng để menu đóng đúng cách trên một số bản Windows.
	procPostMessageW.Call(trayHwnd.Load(), 0, 0, 0)
	switch cmd {
	case menuCopyCode:
		if setClipboardText(fmt.Sprintf("Mã kết nối: %s, mật khẩu: %s, link: %s", code, pass, connectLink(code, pass))) {
			trayBalloon("Điều Khiển Xa", "Đã sao chép mã kết nối và mật khẩu.")
		}
	case menuInvite:
		// v9: xin link hỗ trợ một lần; kết quả về ở luồng nhận, tự
		// sao chép vào clipboard + bong bóng báo hạn dùng.
		if err := requestInvite(); err != nil {
			trayBalloon("Điều Khiển Xa", "Chưa tạo được link hỗ trợ: "+err.Error())
		} else {
			trayBalloon("Điều Khiển Xa", "Đang tạo link hỗ trợ một lần...")
		}
	case menuOpenWin:
		showGuiWindow()
	case menuAutostart:
		enabled, err := toggleAutostart()
		if err != nil {
			trayBalloon("Điều Khiển Xa", "Đổi tự chạy thất bại: "+err.Error())
		} else if enabled {
			trayBalloon("Điều Khiển Xa", "Đã bật tự chạy nền khi đăng nhập Windows.")
		} else {
			trayBalloon("Điều Khiển Xa", "Đã tắt tự chạy khi đăng nhập Windows.")
		}
	case menuUpdate:
		go runUpdate()
	case menuExit:
		trayRemoveIcon()
		os.Exit(0)
	}
}

func trayWndProc(hwnd, msg, wParam, lParam uintptr) uintptr {
	if uint32(msg) == taskbarCreated.Load() && taskbarCreated.Load() != 0 {
		trayAddIcon() // Explorer khởi động lại: thêm lại biểu tượng
		return 0
	}
	switch msg {
	case wmTrayIcon:
		switch lParam {
		case wmRButtonUp, wmContextMenu:
			trayMenu()
		case wmLButtonDbl:
			showGuiWindow()
		}
		return 0
	case wmDestroy:
		trayRemoveIcon()
		return 0
	}
	r, _, _ := procDefWindowProcW.Call(hwnd, msg, wParam, lParam)
	return r
}

// startTray chạy vòng lặp cửa sổ ẩn cho khay hệ thống trên luồng riêng.
// Gọi một lần lúc khởi động; lỗi tạo cửa sổ thì chương trình vẫn chạy
// bình thường không có biểu tượng khay.
func startTray() {
	trayOnce.Do(func() {
		go func() {
			runtime.LockOSThread()
			defer runtime.UnlockOSThread()
			className := utf16Ptr("DieuKhienXaTray")
			wc := wndClass{
				lpfnWndProc:   syscall.NewCallback(trayWndProc),
				lpszClassName: className,
			}
			if r, _, _ := procRegisterClassW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
				fmt.Println("Không tạo được biểu tượng khay hệ thống (RegisterClass lỗi).")
				return
			}
			hwnd, _, _ := procCreateWindowExW.Call(0,
				uintptr(unsafe.Pointer(className)),
				uintptr(unsafe.Pointer(utf16Ptr("DieuKhienXa"))),
				0, 0, 0, 0, 0, 0, 0, 0, 0)
			if hwnd == 0 {
				fmt.Println("Không tạo được biểu tượng khay hệ thống (CreateWindow lỗi).")
				return
			}
			trayHwnd.Store(hwnd)
			if id, _, _ := procRegisterWindowMsg.Call(
				uintptr(unsafe.Pointer(utf16Ptr("TaskbarCreated")))); id != 0 {
				taskbarCreated.Store(uint32(id))
			}
			trayAddIcon()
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
	})
}
