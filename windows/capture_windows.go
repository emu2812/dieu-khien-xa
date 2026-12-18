package main

// Chụp màn hình chính bằng GDI qua syscall (không thư viện ngoài).

import (
	"fmt"
	"image"
	"syscall"
	"unsafe"
)

var (
	user32 = syscall.NewLazyDLL("user32.dll")
	gdi32  = syscall.NewLazyDLL("gdi32.dll")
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
	smCXScreen = 0
	smCYScreen = 1
	srcCopy    = 0x00CC0020
	biRGB      = 0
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
	// Console hiển thị đúng tiếng Việt UTF-8.
	procSetConsoleOutputCP.Call(65001)
	// Nhận kích thước pixel thật từng màn hình (DPI khác nhau giữa các
	// màn hình), tránh lệch tọa độ chuột; máy cũ không có hàm thì lùi lại.
	if r, _, _ := procSetDpiAwarenessCtx.Call(^uintptr(3)); r == 0 { // PER_MONITOR_AWARE_V2 = -4
		procSetProcessDPIAware.Call()
	}
}

func primaryScreenSize() (int, int) {
	w, _, _ := procGetSystemMetrics.Call(smCXScreen)
	h, _, _ := procGetSystemMetrics.Call(smCYScreen)
	return int(w), int(h)
}

// screenSize trả kích thước màn hình đang chọn (v7 nhiều màn hình).
func screenSize() (int, int) {
	m := currentMonitor()
	return m.width(), m.height()
}

// captureScreen chụp màn hình đang chọn, trả ảnh RGBA kích thước thật.
func captureScreen() (*image.RGBA, error) {
	mon := currentMonitor()
	w, h := mon.width(), mon.height()
	if w <= 0 || h <= 0 {
		return nil, fmt.Errorf("không lấy được kích thước màn hình")
	}
	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		return nil, fmt.Errorf("GetDC thất bại")
	}
	defer procReleaseDC.Call(0, hdcScreen)

	hdcMem, _, _ := procCreateCompatibleDC.Call(hdcScreen)
	if hdcMem == 0 {
		return nil, fmt.Errorf("CreateCompatibleDC thất bại")
	}
	defer procDeleteDC.Call(hdcMem)

	hBmp, _, _ := procCreateCompatibleBmp.Call(hdcScreen, uintptr(w), uintptr(h))
	if hBmp == 0 {
		return nil, fmt.Errorf("CreateCompatibleBitmap thất bại")
	}
	defer procDeleteObject.Call(hBmp)

	oldObj, _, _ := procSelectObject.Call(hdcMem, hBmp)
	defer procSelectObject.Call(hdcMem, oldObj)

	ok, _, _ := procBitBlt.Call(hdcMem, 0, 0, uintptr(w), uintptr(h), hdcScreen,
		uintptr(int64(mon.left)), uintptr(int64(mon.top)), srcCopy)
	if ok == 0 {
		return nil, fmt.Errorf("BitBlt thất bại")
	}

	// biHeight âm => dữ liệu top-down (dòng đầu là dòng trên cùng của màn hình).
	bi := bitmapInfoHeader{
		biSize:        40,
		biWidth:       int32(w),
		biHeight:      -int32(h),
		biPlanes:      1,
		biBitCount:    32,
		biCompression: biRGB,
	}
	buf := make([]byte, w*h*4)
	lines, _, _ := procGetDIBits.Call(
		hdcMem, hBmp, 0, uintptr(h),
		uintptr(unsafe.Pointer(&buf[0])),
		uintptr(unsafe.Pointer(&bi)),
		dibRGBColors,
	)
	if lines == 0 {
		return nil, fmt.Errorf("GetDIBits thất bại")
	}

	// GDI trả BGRA; đổi sang RGBA cho image/jpeg.
	img := image.NewRGBA(image.Rect(0, 0, w, h))
	for i := 0; i+3 < len(buf); i += 4 {
		img.Pix[i+0] = buf[i+2] // R
		img.Pix[i+1] = buf[i+1] // G
		img.Pix[i+2] = buf[i+0] // B
		img.Pix[i+3] = 255      // A
	}
	return img, nil
}

// scaleDown thu nhỏ ảnh sao cho chiều rộng không quá maxW (nearest neighbor).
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
	dst := image.NewRGBA(image.Rect(0, 0, nw, nh))
	for y := 0; y < nh; y++ {
		sy := y * h / nh
		srcRow := sy * src.Stride
		dstRow := y * dst.Stride
		for x := 0; x < nw; x++ {
			sx := x * w / nw
			si := srcRow + sx*4
			di := dstRow + x*4
			copy(dst.Pix[di:di+4], src.Pix[si:si+4])
		}
	}
	return dst
}
