package main

// Chụp màn hình chính bằng GDI qua syscall (không thư viện ngoài).
// DC bộ nhớ, bitmap và bộ đệm pixel được tái dùng giữa các khung (chỉ
// tạo lại khi kích thước màn hình đổi) để vòng hình không cấp phát vài
// MB và tạo/hủy handle GDI mỗi khung.

import (
	"fmt"
	"image"
	"sync"
	"syscall"
	"unsafe"
)

var (
	user32   = syscall.NewLazyDLL("user32.dll")
	gdi32    = syscall.NewLazyDLL("gdi32.dll")
	kernel32 = syscall.NewLazyDLL("kernel32.dll")

	procGetDC               = user32.NewProc("GetDC")
	procReleaseDC           = user32.NewProc("ReleaseDC")
	procGetSystemMetrics    = user32.NewProc("GetSystemMetrics")
	procSetProcessDPIAware  = user32.NewProc("SetProcessDPIAware")
	procSetDpiAwarenessCtx  = user32.NewProc("SetProcessDpiAwarenessContext")
	procSetConsoleOutputCP  = kernel32.NewProc("SetConsoleOutputCP")
	procCreateCompatibleDC  = gdi32.NewProc("CreateCompatibleDC")
	procCreateCompatibleBmp = gdi32.NewProc("CreateCompatibleBitmap")
	procSelectObject        = gdi32.NewProc("SelectObject")
	procBitBlt              = gdi32.NewProc("BitBlt")
	procGetDIBits           = gdi32.NewProc("GetDIBits")
	procDeleteObject        = gdi32.NewProc("DeleteObject")
	procDeleteDC            = gdi32.NewProc("DeleteDC")
)

const (
	smCXScreen   = 0
	smCYScreen   = 1
	srcCopy      = 0x00CC0020
	captureBlt   = 0x40000000 // CAPTUREBLT: chụp cả cửa sổ layered (menu, tooltip)
	biRGB        = 0
	dibRGBColors = 0
)

// bitmapInfoHeader khớp BITMAPINFOHEADER của Windows (40 byte).
type bitmapInfoHeader struct {
	biSize          uint32
	biWidth         int32
	biHeight        int32
	biPlanes        uint16
	biBitCount      uint16
	biCompression   uint32
	biSizeImage     uint32
	biXPelsPerMeter int32
	biYPelsPerMeter int32
	biClrUsed       uint32
	biClrImportant  uint32
}

func initPlatform() {
	procSetConsoleOutputCP.Call(65001)
	if r, _, _ := procSetDpiAwarenessCtx.Call(^uintptr(3)); r == 0 {
		procSetProcessDPIAware.Call()
	}
}

func primaryScreenSize() (int, int) {
	w, _, _ := procGetSystemMetrics.Call(smCXScreen)
	h, _, _ := procGetSystemMetrics.Call(smCYScreen)
	return int(w), int(h)
}

func screenSize() (int, int) {
	m := currentMonitor()
	return m.width(), m.height()
}

type capState struct {
	w, h   int
	hdcMem uintptr
	hBmp   uintptr
	oldObj uintptr
	img    *image.RGBA
}

var (
	capMu sync.Mutex
	capSt capState
)

func releaseCapLocked() {
	if capSt.hdcMem != 0 {
		if capSt.oldObj != 0 {
			procSelectObject.Call(capSt.hdcMem, capSt.oldObj)
		}
		procDeleteDC.Call(capSt.hdcMem)
	}
	if capSt.hBmp != 0 {
		procDeleteObject.Call(capSt.hBmp)
	}
	capSt = capState{}
}

// captureScreen chụp màn hình đang chọn: DXGI Desktop Duplication
// trước (chỉ vùng thay đổi, tĩnh không sao chép), lỗi thì lùi GDI.
// Ảnh trả về là bộ đệm dùng chung: khung chụp kế tiếp ghi đè, phía
// gọi dùng xong trước lần chụp sau (vòng hình đúng như vậy).
func captureScreen() (*image.RGBA, error) {
	mon := currentMonitor()
	if mon.width() <= 0 || mon.height() <= 0 {
		return nil, fmt.Errorf("không lấy được kích thước màn hình")
	}
	capMu.Lock()
	defer capMu.Unlock()
	if img, ok := captureDXGILocked(mon); ok {
		return img, nil
	}
	dxgiCaptureStatic = false
	return captureGDILocked(mon)
}

// captureGDILocked chụp bằng GDI, phải gọi dưới capMu.
func captureGDILocked(mon monitorRect) (*image.RGBA, error) {
	w, h := mon.width(), mon.height()
	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		return nil, fmt.Errorf("GetDC thất bại")
	}
	defer procReleaseDC.Call(0, hdcScreen)
	if capSt.w != w || capSt.h != h || capSt.hdcMem == 0 {
		releaseCapLocked()
		hdcMem, _, _ := procCreateCompatibleDC.Call(hdcScreen)
		if hdcMem == 0 {
			return nil, fmt.Errorf("CreateCompatibleDC thất bại")
		}
		hBmp, _, _ := procCreateCompatibleBmp.Call(hdcScreen, uintptr(w), uintptr(h))
		if hBmp == 0 {
			procDeleteDC.Call(hdcMem)
			return nil, fmt.Errorf("CreateCompatibleBitmap thất bại")
		}
		oldObj, _, _ := procSelectObject.Call(hdcMem, hBmp)
		capSt = capState{w: w, h: h, hdcMem: hdcMem, hBmp: hBmp, oldObj: oldObj,
			img: image.NewRGBA(image.Rect(0, 0, w, h))}
	}
	ok, _, _ := procBitBlt.Call(capSt.hdcMem, 0, 0, uintptr(w), uintptr(h), hdcScreen,
		uintptr(int64(mon.left)), uintptr(int64(mon.top)), srcCopy|captureBlt)
	if ok == 0 {
		releaseCapLocked()
		return nil, fmt.Errorf("BitBlt thất bại")
	}
	bi := bitmapInfoHeader{biSize: 40, biWidth: int32(w), biHeight: -int32(h),
		biPlanes: 1, biBitCount: 32, biCompression: biRGB}
	img := capSt.img
	lines, _, _ := procGetDIBits.Call(capSt.hdcMem, capSt.hBmp, 0, uintptr(h),
		uintptr(unsafe.Pointer(&img.Pix[0])), uintptr(unsafe.Pointer(&bi)), dibRGBColors)
	if lines == 0 {
		releaseCapLocked()
		return nil, fmt.Errorf("GetDIBits thất bại")
	}
	pix := img.Pix
	for i := 0; i+3 < len(pix); i += 4 {
		pix[i], pix[i+2] = pix[i+2], pix[i]
		pix[i+3] = 255
	}
	return img, nil
}

var (
	scaleMu  sync.Mutex
	scaleDst *image.RGBA
	scaleMap []int
	scaleKey [4]int
)

// scaleDown thu nhỏ sao cho chiều rộng không quá maxW (nearest
// neighbor, bảng ánh xạ cột đệm sẵn). Ảnh trả về là bộ đệm dùng chung;
// không cần thu nhỏ thì trả nguyên ảnh nguồn.
func scaleDown(src *image.RGBA, maxW int) *image.RGBA {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	if w <= maxW {
		return src
	}
	nw := maxW
	nh := h * maxW / w
	if nh < 1 {
		nh = 1
	}
	scaleMu.Lock()
	defer scaleMu.Unlock()
	if scaleDst == nil || scaleDst.Bounds().Dx() != nw || scaleDst.Bounds().Dy() != nh {
		scaleDst = image.NewRGBA(image.Rect(0, 0, nw, nh))
	}
	key := [4]int{w, h, nw, nh}
	if scaleKey != key {
		scaleMap = make([]int, nw)
		for x := 0; x < nw; x++ {
			scaleMap[x] = x * w / nw * 4
		}
		scaleKey = key
	}
	dst := scaleDst
	for y := 0; y < nh; y++ {
		srcRow := y * h / nh * src.Stride
		dstRow := y * dst.Stride
		for x := 0; x < nw; x++ {
			si := srcRow + scaleMap[x]
			di := dstRow + x*4
			dst.Pix[di] = src.Pix[si]
			dst.Pix[di+1] = src.Pix[si+1]
			dst.Pix[di+2] = src.Pix[si+2]
			dst.Pix[di+3] = 255
		}
	}
	return dst
}
