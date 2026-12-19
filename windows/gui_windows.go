package main

// Giao diện cửa sổ (11.6): mã/mật khẩu, bảo mật lưu cố định, hồ sơ
// quyền và các nút cần thiết hiện rõ ngay cửa sổ chính. Console vẫn
// giữ cho lệnh nâng cao; GUI lỗi thì lùi về console.

import (
	"fmt"
	"os"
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
	procSetWindowLong = user32.NewProc("SetWindowLongPtrW")
	procCallWindow    = user32.NewProc("CallWindowProcW")
	procPostMessage   = user32.NewProc("PostMessageW")
)

const (
	wsOverlapped    = 0x00C80000 // WS_CAPTION|WS_SYSMENU|WS_MINIMIZEBOX: cửa sổ cố định, không kéo giãn/maximize làm lệch bố cục
	wsVisible       = 0x10000000
	wsChild         = 0x40000000
	wsTabStop       = 0x00010000
	ssCenter        = 0x00000001
	bsPushButton    = 0x00000000
	bsDefPushButton = 0x00000001
	bsAutoCheckBox  = 0x00000003
	bsAutoRadio     = 0x00000009
	wsGroup         = 0x00020000
	wsBorder        = 0x00800000
	esCenter        = 0x00000001
	esPassword      = 0x00000020
	esNumber        = 0x00002000
	bmGetCheck      = 0x00F0
	bmSetCheck      = 0x00F1
	bstChecked      = 1
	wmCommand       = 0x0111
	wmTimer         = 0x0113
	wmClose         = 0x0010
	wmCtlColorStatic = 0x0138
	wmCtlColorBtn    = 0x0135
	wmSetFont       = 0x0030
	swShow          = 5
	cwUseDefault    = 0x80000000
	idcArrow        = 32512
	transparentBk   = 1

	btnCopyLink   = 2001
	btnBackground = 2002
	btnUpdate     = 2003
	btnStop       = 2004
	btnConnectOther = 2005
	btnFixedToggle  = 2006
	btnChangePass   = 2007
	btnProfileView  = 2008
	btnProfileHelp  = 2009
	btnProfileFull  = 2010
)

var (
	guiHwnd    atomic.Uintptr
	guiCode    atomic.Uintptr
	guiPass    atomic.Uintptr
	guiStatus  atomic.Uintptr
	guiOtherCode atomic.Uintptr
	guiOtherPass atomic.Uintptr
	guiFixedToggle atomic.Uintptr
	guiFixedPass atomic.Uintptr
	guiSavedStatus atomic.Uintptr
	guiProfileView atomic.Uintptr
	guiProfileHelp atomic.Uintptr
	guiProfileFull atomic.Uintptr
	guiUpdateBtn atomic.Uintptr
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

func setChecked(hwnd uintptr, checked bool) {
	if hwnd == 0 {
		return
	}
	v := uintptr(0)
	if checked {
		v = bstChecked
	}
	procSendMessageW.Call(hwnd, bmSetCheck, v, 0)
}

func isChecked(hwnd uintptr) bool {
	if hwnd == 0 {
		return false
	}
	r, _, _ := procSendMessageW.Call(hwnd, bmGetCheck, 0, 0)
	return r == bstChecked
}

var lastGuiText string
var lastGuiPass string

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
	profile := hostProfile.Load()
	saved := "Chưa lưu · tắt mở sẽ đổi mã và mật khẩu"
	if fixed {
		saved = "Đã lưu · tắt mở vẫn giữ nguyên"
	}
	latest, _ := latestKnownVersion.Load().(string)
	key := fmt.Sprintf("%s|%s|%s|%s|%d|%s", code, pass, status, kind, profile, latest)
	if key == lastGuiText {
		return
	}
	lastGuiText = key
	setText(guiCode.Load(), code)
	setText(guiPass.Load(), "Mật khẩu  "+pass+"   ·   "+kind)
	setText(guiStatus.Load(), status)
	setChecked(guiFixedToggle.Load(), fixed)
	setText(guiSavedStatus.Load(), saved)
	setChecked(guiProfileView.Load(), profile == profileView)
	setChecked(guiProfileHelp.Load(), profile == profileSupport)
	setChecked(guiProfileFull.Load(), profile == profileFull)
	if latest != "" && compareVersions(latest, appVersion) > 0 {
		setText(guiUpdateBtn.Load(), "Cập nhật bản "+latest)
	} else {
		setText(guiUpdateBtn.Load(), "Cập nhật")
	}
	// Chỉ đồng bộ ô mật khẩu cố định khi mật khẩu thật đổi và người dùng
	// chưa sửa dở một giá trị khác.
	if pass != lastGuiPass {
		if cur := getText(guiFixedPass.Load()); cur == "" || cur == lastGuiPass {
			setText(guiFixedPass.Load(), pass)
		}
		lastGuiPass = pass
	}
}

var editOldProc = map[uintptr]uintptr{}
var editEnterCmd = map[uintptr]uintptr{}

func editSubclassProc(hwnd, msg, wParam, lParam uintptr) uintptr {
	if msg == 0x0100 && wParam == 13 { // WM_KEYDOWN Enter
		if cmd, ok := editEnterCmd[hwnd]; ok {
			procPostMessage.Call(guiHwnd.Load(), wmCommand, cmd, 0)
			return 0
		}
	}
	r, _, _ := procCallWindow.Call(editOldProc[hwnd], hwnd, msg, wParam, lParam)
	return r
}

// enterSubclass: Enter trong ô nhập = bấm nút tương ứng; giới hạn độ dài.
func enterSubclass(hwnd uintptr, cmd uintptr, maxLen uintptr) {
	if hwnd == 0 {
		return
	}
	procSendMessageW.Call(hwnd, 0x00C5, maxLen, 0) // EM_LIMITTEXT
	editEnterCmd[hwnd] = cmd
	old, _, _ := procSetWindowLong.Call(hwnd, uintptr(^uintptr(3)), syscall.NewCallback(editSubclassProc)) // GWLP_WNDPROC=-4
	editOldProc[hwnd] = old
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
		case btnFixedToggle:
			code, pass, fixed, _ := snapshotCreds()
			if isChecked(guiFixedToggle.Load()) {
				newPass := getText(guiFixedPass.Load())
				if newPass == "" {
					newPass = pass
				}
				if !validFixedPass(newPass) {
					setChecked(guiFixedToggle.Load(), fixed)
					setText(guiSavedStatus.Load(), "Mật khẩu cố định phải gồm 4-8 chữ số")
					return 0
				}
				if _, err := saveFixedConfig(code, newPass); err != nil {
					setChecked(guiFixedToggle.Load(), fixed)
					setText(guiSavedStatus.Load(), "Không lưu được: "+err.Error())
					return 0
				}
				setCreds(code, newPass, true)
				setText(guiSavedStatus.Load(), "Đã lưu · tắt mở vẫn giữ nguyên")
			} else {
				if _, err := deleteFixedConfig(); err != nil {
					setChecked(guiFixedToggle.Load(), fixed)
					setText(guiSavedStatus.Load(), "Không xóa được mã cố định: "+err.Error())
					return 0
				}
				newCode, newPass := randomDigits(6), randomDigits(4)
				setCreds(newCode, newPass, false)
				setText(guiSavedStatus.Load(), "Đã tắt mã cố định · mã mới chỉ dùng lần này")
			}
			lastGuiText = ""
			guiRefresh()
		case btnChangePass:
			code, _, _, _ := snapshotCreds()
			newPass := getText(guiFixedPass.Load())
			if !validFixedPass(newPass) {
				setText(guiSavedStatus.Load(), "Mật khẩu cố định phải gồm 4-8 chữ số")
				return 0
			}
			if _, err := saveFixedConfig(code, newPass); err != nil {
				setText(guiSavedStatus.Load(), "Không lưu được: "+err.Error())
				return 0
			}
			setCreds(code, newPass, true)
			setText(guiSavedStatus.Load(), "Đã đổi và lưu mật khẩu · tắt mở vẫn giữ nguyên")
			lastGuiText = ""
			guiRefresh()
		case btnProfileView, btnProfileHelp, btnProfileFull:
			var profile int32 = profileFull
			switch wParam & 0xFFFF {
			case btnProfileView:
				profile = profileView
			case btnProfileHelp:
				profile = profileSupport
			}
			if err := saveProfileConfig(profile); err != nil {
				setText(guiSavedStatus.Load(), "Không lưu được hồ sơ quyền: "+err.Error())
			} else {
				setText(guiSavedStatus.Load(), "Đã lưu hồ sơ quyền: "+profileName(profile))
			}
			lastGuiText = ""
			guiRefresh()
		case btnBackground:
			hideGuiToBackground()
		case btnUpdate:
			go runUpdate()
		case btnStop:
			os.Exit(0)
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
	case wmCtlColorStatic, wmCtlColorBtn:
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
		winX, winY := (sw-440)/2, (sh-790)/2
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
			uintptr(int64(winX)), uintptr(int64(winY)), 440, 790, 0, 0, 0, 0)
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

		guiControl("STATIC", "Điều Khiển Xa  ·  bản "+appVersion, wsChild|wsVisible|ssCenter, 20, 24, 384, 36, 0, titleFont)
		guiControl("STATIC", "Máy của tôi", wsChild|wsVisible|ssCenter, 20, 66, 384, 24, 0, smallFont)
		initCode, initPass, initFixed, _ := snapshotCreds()
		guiCode.Store(guiControl("STATIC", initCode, wsChild|wsVisible|ssCenter, 20, 94, 384, 76, 0, codeFont))
		guiPass.Store(guiControl("STATIC", "", wsChild|wsVisible|ssCenter, 20, 176, 384, 34, 0, passFont))
		guiStatus.Store(guiControl("STATIC", "Đang chờ kết nối", wsChild|wsVisible|ssCenter, 20, 216, 384, 24, 0, smallFont))
		// Quan trọng nhất ngay dưới mã: sao chép link, chạy nền, cập nhật, dừng.
		guiControl("BUTTON", "Sao chép link", wsChild|wsVisible|wsTabStop|bsDefPushButton, 52, 248, 320, 44, btnCopyLink, btnFont)
		guiControl("BUTTON", "Chạy nền", wsChild|wsVisible|wsTabStop|bsPushButton, 52, 302, 100, 40, btnBackground, btnFont)
		guiUpdateBtn.Store(guiControl("BUTTON", "Cập nhật", wsChild|wsVisible|wsTabStop|bsPushButton, 162, 302, 100, 40, btnUpdate, btnFont))
		guiControl("BUTTON", "Dừng", wsChild|wsVisible|wsTabStop|bsPushButton, 272, 302, 100, 40, btnStop, btnFont)
		// Bảo mật hiện rõ nhưng dưới nhóm chính.
		guiControl("STATIC", "Bảo mật", wsChild|wsVisible|ssCenter, 20, 356, 384, 24, 0, btnFont)
		guiFixedToggle.Store(guiControl("BUTTON", "Lưu mã cố định", wsChild|wsVisible|wsTabStop|bsAutoCheckBox, 52, 386, 150, 30, btnFixedToggle, btnFont))
		setChecked(guiFixedToggle.Load(), initFixed)
		guiControl("STATIC", "Mật khẩu cố định", wsChild|wsVisible|ssCenter, 52, 420, 180, 20, 0, smallFont)
		guiFixedPass.Store(guiControl("EDIT", initPass, wsChild|wsVisible|wsTabStop|wsBorder|esCenter|esNumber|esPassword, 52, 442, 180, 40, 0, passFont))
		enterSubclass(guiFixedPass.Load(), btnChangePass, 8)
		lastGuiPass = initPass
		guiControl("BUTTON", "Đổi mật khẩu", wsChild|wsVisible|wsTabStop|bsPushButton, 244, 442, 128, 40, btnChangePass, btnFont)
		guiSavedStatus.Store(guiControl("STATIC", "", wsChild|wsVisible|ssCenter, 20, 488, 384, 24, 0, smallFont))
		guiControl("STATIC", "Hồ sơ quyền", wsChild|wsVisible|ssCenter, 20, 518, 384, 24, 0, btnFont)
		guiProfileView.Store(guiControl("BUTTON", "Chỉ xem", wsChild|wsVisible|wsTabStop|wsGroup|bsAutoRadio, 52, 546, 96, 28, btnProfileView, smallFont))
		guiProfileHelp.Store(guiControl("BUTTON", "Hỗ trợ", wsChild|wsVisible|wsTabStop|bsAutoRadio, 160, 546, 96, 28, btnProfileHelp, smallFont))
		guiProfileFull.Store(guiControl("BUTTON", "Toàn quyền", wsChild|wsVisible|wsTabStop|bsAutoRadio, 268, 546, 104, 28, btnProfileFull, smallFont))
		guiControl("STATIC", "Điều khiển máy khác", wsChild|wsVisible|ssCenter, 20, 590, 384, 24, 0, btnFont)
		guiControl("STATIC", "Mã máy kia", wsChild|wsVisible|ssCenter, 52, 618, 152, 20, 0, smallFont)
		guiControl("STATIC", "Mật khẩu", wsChild|wsVisible|ssCenter, 220, 618, 152, 20, 0, smallFont)
		guiOtherCode.Store(guiControl("EDIT", "", wsChild|wsVisible|wsTabStop|wsBorder|esCenter|esNumber, 52, 640, 152, 40, 0, passFont))
		enterSubclass(guiOtherCode.Load(), btnConnectOther, 6)
		guiOtherPass.Store(guiControl("EDIT", "", wsChild|wsVisible|wsTabStop|wsBorder|esCenter|esNumber|esPassword, 220, 640, 152, 40, 0, passFont))
		enterSubclass(guiOtherPass.Load(), btnConnectOther, 8)
		guiControl("BUTTON", "Kết nối máy kia", wsChild|wsVisible|wsTabStop|bsPushButton, 52, 690, 320, 44, btnConnectOther, btnFont)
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
