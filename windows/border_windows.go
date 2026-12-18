package main

// Viền báo đang bị điều khiển (v11): cửa sổ overlay trong suốt, xuyên
// chuột, luôn trên cùng, vẽ viền xanh quanh màn hình đang chia sẻ khi
// có viewer; ẩn khi mọi người ngắt. Loại khỏi hình chụp bằng
// SetWindowDisplayAffinity(WDA_EXCLUDEFROMCAPTURE) nếu Windows hỗ trợ,
// để người xem không thấy viền và không tạo vòng lặp ô lưới ở mép.

import (
	"runtime"
	"sync"
	"sync/atomic"
	"syscall"
	"unsafe"
)

var (
	procSetWindowPos        = user32.NewProc("SetWindowPos")
	procSetLayeredWindowAtt = user32.NewProc("SetLayeredWindowAttributes")
	procSetWindowDisplayAff = user32.NewProc("SetWindowDisplayAffinity")
	procBeginPaint          = user32.NewProc("BeginPaint")
	procEndPaint            = user32.NewProc("EndPaint")
	procFillRect            = user32.NewProc("FillRect")
	procFrameRect           = user32.NewProc("FrameRect")
	procInvalidateRect      = user32.NewProc("InvalidateRect")
	procCreateSolidBrush    = gdi32.NewProc("CreateSolidBrush")
)

const (
	wsPopup        = 0x80000000
	wsExTopmost    = 0x00000008
	wsExTransparent = 0x00000020
	wsExToolWindow = 0x00000080
	wsExLayered    = 0x00080000
	wsExNoActivate = 0x08000000

	swShowNoAct = 4

	hwndTopmost  = ^uintptr(0) // HWND_TOPMOST = -1
	swpNoActivate = 0x0010
	swpShowWindow = 0x0040

	lwaColorKey           = 0x00000001
	wdaExcludeFromCapture = 0x00000011

	wmPaint      = 0x000F
	wmEraseBkgnd = 0x0014
	wmAppBorder  = wmUser + 40 // wParam 1 = hiện, 0 = ẩn

	borderColor = 0x0053C800 // COLORREF BGR: xanh lá #00C853
	borderThick = 4
)

type paintStruct struct {
	hdc         uintptr
	fErase      int32
	rcPaint     rectWin
	fRestore    int32
	fIncUpdate  int32
	rgbReserved [32]byte
}

var (
	borderHwnd  atomic.Uintptr
	borderOnce  sync.Once
	borderW     atomic.Int32
	borderH     atomic.Int32
	borderShown atomic.Bool
)

func borderWndProc(hwnd, msg, wParam, lParam uintptr) uintptr {
	switch msg {
	case wmAppBorder:
		if wParam == 1 {
			mon := currentMonitor()
			borderW.Store(int32(mon.width()))
			borderH.Store(int32(mon.height()))
			procSetWindowPos.Call(hwnd, hwndTopmost,
				uintptr(int64(mon.left)), uintptr(int64(mon.top)),
				uintptr(mon.width()), uintptr(mon.height()),
				swpNoActivate|swpShowWindow)
			procInvalidateRect.Call(hwnd, 0, 1)
		} else {
			procShowWindow.Call(hwnd, swHide)
		}
		return 0
	case wmEraseBkgnd:
		return 1 // nền trong suốt bằng color key, không xóa nền
	case wmPaint:
		var ps paintStruct
		hdc, _, _ := procBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		if hdc != 0 {
			w, h := int(borderW.Load()), int(borderH.Load())
			if w > 0 && h > 0 {
				// Tô đen toàn bộ (màu khóa trong suốt) rồi vẽ viền.
				black, _, _ := procCreateSolidBrush.Call(0)
				full := rectWin{0, 0, int32(w), int32(h)}
				procFillRect.Call(hdc, uintptr(unsafe.Pointer(&full)), black)
				procDeleteObject.Call(black)
				brush, _, _ := procCreateSolidBrush.Call(borderColor)
				for i := int32(0); i < borderThick; i++ {
					r := rectWin{i, i, int32(w) - i, int32(h) - i}
					procFrameRect.Call(hdc, uintptr(unsafe.Pointer(&r)), brush)
				}
				procDeleteObject.Call(brush)
			}
			procEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		}
		return 0
	case wmDestroy:
		return 0
	}
	r, _, _ := procDefWindowProcW.Call(hwnd, msg, wParam, lParam)
	return r
}

// startBorderWindow tạo cửa sổ viền một lần trên luồng riêng.
func startBorderWindow() {
	borderOnce.Do(func() {
		go func() {
			runtime.LockOSThread()
			defer runtime.UnlockOSThread()
			className := utf16Ptr("DieuKhienXaBorder")
			wc := wndClass{
				lpfnWndProc:   syscall.NewCallback(borderWndProc),
				lpszClassName: className,
			}
			if r, _, _ := procRegisterClassW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
				return
			}
			hwnd, _, _ := procCreateWindowExW.Call(
				wsExTopmost|wsExTransparent|wsExToolWindow|wsExLayered|wsExNoActivate,
				uintptr(unsafe.Pointer(className)),
				uintptr(unsafe.Pointer(utf16Ptr("DieuKhienXaBorder"))),
				wsPopup, 0, 0, 10, 10, 0, 0, 0, 0)
			if hwnd == 0 {
				return
			}
			procSetLayeredWindowAtt.Call(hwnd, 0, 255, lwaColorKey)
			// Không để viền lọt vào hình gửi cho người xem (Win10 2004+).
			procSetWindowDisplayAff.Call(hwnd, wdaExcludeFromCapture)
			borderHwnd.Store(hwnd)
			if borderShown.Load() {
				procPostMessageW.Call(hwnd, wmAppBorder, 1, 0)
			}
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

// setControlBorder hiện/ẩn viền báo đang bị điều khiển.
func setControlBorder(on bool) {
	borderShown.Store(on)
	startBorderWindow()
	if hwnd := borderHwnd.Load(); hwnd != 0 {
		w := uintptr(0)
		if on {
			w = 1
		}
		procPostMessageW.Call(hwnd, wmAppBorder, w, 0)
	}
}
