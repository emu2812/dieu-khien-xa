package main

// Nhiều màn hình (giao thức v7): liệt kê màn hình bằng EnumDisplayMonitors,
// chọn màn hình để chụp và điều khiển chuột theo đúng màn hình đó,
// kể cả màn hình phụ có tọa độ âm.

import (
	"sort"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"
)

var (
	procEnumDisplayMonitors = user32.NewProc("EnumDisplayMonitors")
	procGetMonitorInfoW     = user32.NewProc("GetMonitorInfoW")
)

// monitorRect là vùng pixel của một màn hình trong tọa độ ảo Windows
// (màn hình phụ có thể có left/top âm).
type monitorRect struct {
	left, top, right, bottom int32
	primary                  bool
}

func (m monitorRect) width() int  { return int(m.right - m.left) }
func (m monitorRect) height() int { return int(m.bottom - m.top) }

type rectWin struct{ left, top, right, bottom int32 }

type monitorInfoWin struct {
	cbSize    uint32
	rcMonitor rectWin
	rcWork    rectWin
	dwFlags   uint32
}

const monitorInfoPrimary = 0x00000001

// selectedScreen: chỉ số màn hình đang chụp/điều khiển (0 = màn hình chính).
var selectedScreen atomic.Int32

// forceFrame tăng mỗi khi đổi màn hình để luồng hình gửi khung mới ngay,
// không chờ khung thay đổi.
var forceFrame atomic.Int64

// Danh sách màn hình được đệm 2 giây: hàm này bị gọi mỗi khung hình và
// mỗi lần di chuột, liệt kê lại qua EnumDisplayMonitors mỗi lần vừa tốn
// CPU vừa tạo callback Go mới (Go giới hạn tổng số callback, tạo mãi sẽ
// hết và chương trình sập sau vài nghìn lần gọi). Callback tạo một lần
// duy nhất, kết quả ghi vào biến toàn cục dưới khóa.
var (
	monMu       sync.Mutex
	monCache    []monitorRect
	monCacheAt  time.Time
	monCollect  []monitorRect
	monCallback uintptr
	monCbOnce   sync.Once
)

func enumMonitorsNow() []monitorRect {
	monCbOnce.Do(func() {
		monCallback = syscall.NewCallback(func(hMon, hdc, lprc, data uintptr) uintptr {
			var mi monitorInfoWin
			mi.cbSize = uint32(unsafe.Sizeof(mi))
			r, _, _ := procGetMonitorInfoW.Call(hMon, uintptr(unsafe.Pointer(&mi)))
			if r != 0 {
				monCollect = append(monCollect, monitorRect{
					left: mi.rcMonitor.left, top: mi.rcMonitor.top,
					right: mi.rcMonitor.right, bottom: mi.rcMonitor.bottom,
					primary: mi.dwFlags&monitorInfoPrimary != 0,
				})
			}
			return 1 // tiếp tục liệt kê
		})
	})
	monCollect = monCollect[:0]
	procEnumDisplayMonitors.Call(0, 0, monCallback, 0)
	if len(monCollect) == 0 {
		w, h := primaryScreenSize()
		return []monitorRect{{left: 0, top: 0, right: int32(w), bottom: int32(h), primary: true}}
	}
	mons := make([]monitorRect, len(monCollect))
	copy(mons, monCollect)
	sort.SliceStable(mons, func(i, j int) bool {
		return mons[i].primary && !mons[j].primary
	})
	return mons
}

// listMonitors trả danh sách màn hình (màn hình chính đứng đầu), đệm 2
// giây nên cắm/rút màn hình được nhận trong tối đa 2 giây. Người gọi
// không được sửa slice trả về.
func listMonitors() []monitorRect {
	monMu.Lock()
	defer monMu.Unlock()
	if monCache == nil || time.Since(monCacheAt) > 2*time.Second {
		monCache = enumMonitorsNow()
		monCacheAt = time.Now()
	}
	return monCache
}

func screenCount() int { return len(listMonitors()) }

// currentMonitor trả màn hình đang chọn; chỉ số ngoài khoảng thì kẹp lại.
func currentMonitor() monitorRect {
	mons := listMonitors()
	i := int(selectedScreen.Load())
	if i < 0 || i >= len(mons) {
		i = 0
	}
	return mons[i]
}

// setSelectedScreen đổi màn hình đang chụp/điều khiển, trả chỉ số thật dùng.
func setSelectedScreen(i int) int {
	mons := listMonitors()
	if i < 0 || i >= len(mons) {
		i = 0
	}
	selectedScreen.Store(int32(i))
	forceFrame.Add(1)
	return i
}

const (
	smXVirtualScreen  = 76
	smYVirtualScreen  = 77
	smCXVirtualScreen = 78
	smCYVirtualScreen = 79
)

var (
	vbMu    sync.Mutex
	vbCache [4]int
	vbAt    time.Time
)

// virtualBounds trả vùng ảo chứa mọi màn hình (gốc có thể âm), đệm 2
// giây vì bị gọi mỗi lần di chuột.
func virtualBounds() (x, y, w, h int) {
	vbMu.Lock()
	if !vbAt.IsZero() && time.Since(vbAt) <= 2*time.Second {
		v := vbCache
		vbMu.Unlock()
		return v[0], v[1], v[2], v[3]
	}
	vbMu.Unlock()
	x, y, w, h = virtualBoundsNow()
	vbMu.Lock()
	vbCache = [4]int{x, y, w, h}
	vbAt = time.Now()
	vbMu.Unlock()
	return x, y, w, h
}

func virtualBoundsNow() (x, y, w, h int) {
	gx, _, _ := procGetSystemMetrics.Call(smXVirtualScreen)
	gy, _, _ := procGetSystemMetrics.Call(smYVirtualScreen)
	gw, _, _ := procGetSystemMetrics.Call(smCXVirtualScreen)
	gh, _, _ := procGetSystemMetrics.Call(smCYVirtualScreen)
	// GetSystemMetrics trả int có dấu trong thanh ghi; ép qua int32 để
	// giữ dấu âm của màn hình phụ nằm bên trái/trên màn hình chính.
	x, y, w, h = int(int32(gx)), int(int32(gy)), int(int32(gw)), int(int32(gh))
	if w <= 0 || h <= 0 {
		m := currentMonitor()
		return int(m.left), int(m.top), m.width(), m.height()
	}
	return x, y, w, h
}
