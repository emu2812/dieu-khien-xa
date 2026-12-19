package main

// Chụp màn hình bằng DXGI Desktop Duplication (Windows 8+) qua COM
// syscall thuần, không thư viện ngoài — đường chụp của các app lớn
// (AnyDesk/RustDesk/Parsec đều dùng DXGI thay GDI):
//   - GPU giao khung khi màn hình thật sự đổi; tĩnh thì AcquireNextFrame
//     hết hạn chờ và không sao chép pixel nào.
//   - Chỉ sao chép các vùng thay đổi (dirty rects) từ staging texture
//     về bộ đệm CPU dùng chung; có vùng di chuyển (move rects) hoặc
//     không lấy được dirty rects thì sao chép toàn khung.
//   - Mọi lỗi (khóa máy, đổi chế độ hiển thị, mất quyền truy cập,
//     màn hình xoay, định dạng lạ, màn hình thuộc GPU khác) đều hủy
//     phiên DXGI, nghỉ vài giây rồi thử lại, và khung đó lùi về GDI
//     như bản cũ — không bao giờ tệ hơn trước.
//
// Chỉ số vtable đối chiếu từ header dxgi1_2.h/d3d11.h:
//   IDXGIDevice::GetAdapter 7, IDXGIAdapter::EnumOutputs 7,
//   IDXGIOutput::GetDesc 7, IDXGIOutput1::DuplicateOutput 22,
//   IDXGIOutputDuplication::GetDesc 7, AcquireNextFrame 8,
//   GetFrameDirtyRects 9, GetFrameMoveRects 10, ReleaseFrame 14,
//   ID3D11Device::CreateTexture2D 5,
//   ID3D11DeviceContext::Map 14, Unmap 15, CopyResource 47.

import (
	"fmt"
	"image"
	"syscall"
	"time"
	"unsafe"
)

var (
	d3d11                    = syscall.NewLazyDLL("d3d11.dll")
	procD3D11CreateDevice    = d3d11.NewProc("D3D11CreateDevice")
	dxgiCaptureStatic        bool // khung vừa chụp là tĩnh (DXGI báo không có khung mới)
	dxgiLoggedFallback       bool
)

const (
	d3dDriverTypeHardware = 1
	d3d11SDKVersion       = 7
	d3d11CreateBGRA       = 0x20 // D3D11_CREATE_DEVICE_BGRA_SUPPORT
	dxgiFormatBGRA8       = 87   // DXGI_FORMAT_B8G8R8A8_UNORM
	d3d11UsageStaging     = 3
	d3d11CPUAccessRead    = 0x20000
	d3d11MapRead          = 1

	hrWaitTimeout  = int32(-2005270496) // DXGI_ERROR_WAIT_TIMEOUT 0x887A0027
	hrAccessLost   = int32(-2005270497) // DXGI_ERROR_ACCESS_LOST 0x887A0026
	hrAccessDenied = int32(-2005270498) // DXGI_ERROR_ACCESS_DENIED 0x887A0025
)

var (
	iidIDXGIDevice     = guid{0x54ec77fa, 0x1377, 0x44e6, [8]byte{0x8c, 0x32, 0x88, 0xfd, 0x5f, 0x44, 0xc8, 0x4c}}
	iidIDXGIOutput1    = guid{0x00cddea8, 0x939b, 0x4b83, [8]byte{0xa3, 0x40, 0xa6, 0x85, 0x22, 0x66, 0x66, 0xcc}}
	iidID3D11Texture2D = guid{0x6f15aaf2, 0xd208, 0x4e89, [8]byte{0x9a, 0xb4, 0x48, 0x95, 0x35, 0xd3, 0x4f, 0x9c}}
)

// comCall gọi phương thức COM ở chỉ số slot trong vtable.
func comCall(obj uintptr, slot int, args ...uintptr) uintptr {
	vtbl := *(*uintptr)(unsafe.Pointer(obj))
	fn := *(*uintptr)(unsafe.Pointer(vtbl + uintptr(slot)*unsafe.Sizeof(uintptr(0))))
	r, _, _ := syscall.SyscallN(fn, append([]uintptr{obj}, args...)...)
	return r
}

func comRelease(obj uintptr) {
	if obj != 0 {
		comCall(obj, 2) // IUnknown::Release
	}
}

func comQI(obj uintptr, iid *guid) uintptr {
	var out uintptr
	hr := int32(comCall(obj, 0, uintptr(unsafe.Pointer(iid)), uintptr(unsafe.Pointer(&out))))
	if hr < 0 {
		return 0
	}
	return out
}

type dxgiOutputDesc struct {
	deviceName [32]uint16
	coords     rectWin
	attached   int32
	rotation   uint32
	monitor    uintptr
}

type dxgiOutduplDesc struct {
	modeWidth, modeHeight   uint32
	refreshNum, refreshDen  uint32
	format, scanline, scale uint32
	rotation                uint32
	inSystemMemory          int32
}

type dxgiFrameInfo struct {
	lastPresent      int64
	lastMouseUpdate  int64
	accumulated      uint32
	rectsCoalesced   int32
	protectedMasked  int32
	pointerX         int32
	pointerY         int32
	pointerVisible   int32
	metadataSize     uint32
	pointerShapeSize uint32
}

type d3d11Texture2DDesc struct {
	width, height    uint32
	mipLevels        uint32
	arraySize        uint32
	format           uint32
	sampleCount      uint32
	sampleQuality    uint32
	usage            uint32
	bindFlags        uint32
	cpuAccessFlags   uint32
	miscFlags        uint32
}

type d3d11Mapped struct {
	data       uintptr
	rowPitch   uint32
	depthPitch uint32
}

type dxgiState struct {
	dev, ctx, dup, staging uintptr
	w, h                   int
	mon                    monitorRect
	img                    *image.RGBA
	hasFrame               bool
	broken                 bool // lỗi giữa khung: hủy phiên ở lần chụp sau, sau khi ReleaseFrame
	dirty                  []rectWin
	failUntil              time.Time
}

var dxgiSt dxgiState

func dxgiTeardownLocked() {
	comRelease(dxgiSt.staging)
	comRelease(dxgiSt.dup)
	comRelease(dxgiSt.ctx)
	comRelease(dxgiSt.dev)
	keep := dxgiSt.failUntil
	dxgiSt = dxgiState{failUntil: keep}
}

// dxgiInitLocked dựng D3D11 device + duplication cho đúng màn hình đang
// chọn (khớp theo tọa độ DesktopCoordinates). Lỗi ở bất kỳ bước nào đều
// dọn sạch và hẹn thử lại sau vài giây; phía gọi lùi về GDI.
func dxgiInitLocked(mon monitorRect) bool {
	fail := func(why string) bool {
		dxgiTeardownLocked()
		dxgiSt.failUntil = time.Now().Add(5 * time.Second)
		if !dxgiLoggedFallback {
			dxgiLoggedFallback = true
			fmt.Println("Chụp màn hình DXGI không dùng được (" + why + "), tạm dùng GDI.")
		}
		return false
	}
	var dev, ctx uintptr
	hr := int32(0)
	r, _, _ := procD3D11CreateDevice.Call(0, d3dDriverTypeHardware, 0,
		d3d11CreateBGRA, 0, 0, d3d11SDKVersion,
		uintptr(unsafe.Pointer(&dev)), 0, uintptr(unsafe.Pointer(&ctx)))
	hr = int32(r)
	if hr < 0 || dev == 0 || ctx == 0 {
		comRelease(ctx)
		comRelease(dev)
		return fail("D3D11CreateDevice")
	}
	dxgiSt.dev, dxgiSt.ctx = dev, ctx

	dxgiDev := comQI(dev, &iidIDXGIDevice)
	if dxgiDev == 0 {
		return fail("IDXGIDevice")
	}
	var adapter uintptr
	hr = int32(comCall(dxgiDev, 7, uintptr(unsafe.Pointer(&adapter)))) // GetAdapter
	comRelease(dxgiDev)
	if hr < 0 || adapter == 0 {
		return fail("GetAdapter")
	}
	defer comRelease(adapter)

	// Tìm output khớp tọa độ màn hình đang chọn. Màn hình thuộc GPU
	// khác adapter này sẽ không khớp và lùi GDI (vẫn đúng hình).
	var dup uintptr
	for i := 0; i < 16 && dup == 0; i++ {
		var output uintptr
		hr = int32(comCall(adapter, 7, uintptr(i), uintptr(unsafe.Pointer(&output)))) // EnumOutputs
		if hr < 0 || output == 0 {
			break
		}
		var desc dxgiOutputDesc
		comCall(output, 7, uintptr(unsafe.Pointer(&desc))) // IDXGIOutput::GetDesc
		if desc.coords.left == mon.left && desc.coords.top == mon.top &&
			desc.coords.right == mon.right && desc.coords.bottom == mon.bottom {
			out1 := comQI(output, &iidIDXGIOutput1)
			if out1 != 0 {
				hr = int32(comCall(out1, 22, dev, uintptr(unsafe.Pointer(&dup)))) // DuplicateOutput
				comRelease(out1)
				if hr < 0 {
					dup = 0
				}
			}
		}
		comRelease(output)
	}
	if dup == 0 {
		return fail("DuplicateOutput")
	}
	dxgiSt.dup = dup

	var dd dxgiOutduplDesc
	comCall(dup, 7, uintptr(unsafe.Pointer(&dd))) // GetDesc
	w, h := int(dd.modeWidth), int(dd.modeHeight)
	if w != mon.width() || h != mon.height() || dd.format != dxgiFormatBGRA8 ||
		(dd.rotation != 0 && dd.rotation != 1) {
		return fail("định dạng/xoay màn hình không hỗ trợ")
	}

	// Staging texture để đọc pixel về CPU.
	td := d3d11Texture2DDesc{
		width: uint32(w), height: uint32(h), mipLevels: 1, arraySize: 1,
		format: dxgiFormatBGRA8, sampleCount: 1,
		usage: d3d11UsageStaging, cpuAccessFlags: d3d11CPUAccessRead,
	}
	var staging uintptr
	hr = int32(comCall(dev, 5, uintptr(unsafe.Pointer(&td)), 0,
		uintptr(unsafe.Pointer(&staging)))) // CreateTexture2D
	if hr < 0 || staging == 0 {
		return fail("CreateTexture2D staging")
	}
	dxgiSt.staging = staging
	dxgiSt.w, dxgiSt.h, dxgiSt.mon = w, h, mon
	dxgiSt.img = image.NewRGBA(image.Rect(0, 0, w, h))
	dxgiSt.hasFrame = false
	if dxgiSt.dirty == nil {
		dxgiSt.dirty = make([]rectWin, 512)
	}
	if dxgiLoggedFallback {
		dxgiLoggedFallback = false
		fmt.Println("Chụp màn hình DXGI đã dùng lại được.")
	}
	return true
}

// captureDXGILocked chụp một khung bằng DXGI. Trả (ảnh, true) khi có
// hình dùng được (kể cả khung tĩnh giữ nguyên), (nil, false) để phía
// gọi lùi về GDI cho khung này. Phải gọi dưới capMu.
func captureDXGILocked(mon monitorRect) (*image.RGBA, bool) {
	dxgiCaptureStatic = false
	if dxgiSt.broken {
		dxgiTeardownLocked()
	}
	if dxgiSt.dup == 0 || dxgiSt.mon != mon {
		if time.Now().Before(dxgiSt.failUntil) && dxgiSt.dup == 0 {
			return nil, false
		}
		dxgiTeardownLocked()
		if !dxgiInitLocked(mon) {
			return nil, false
		}
	}

	var info dxgiFrameInfo
	var resource uintptr
	hr := int32(comCall(dxgiSt.dup, 8, 16,
		uintptr(unsafe.Pointer(&info)),
		uintptr(unsafe.Pointer(&resource)))) // AcquireNextFrame
	if hr == hrWaitTimeout {
		// Không có khung mới: màn hình tĩnh, giữ nguyên ảnh cũ,
		// không sao chép pixel nào.
		if dxgiSt.hasFrame {
			dxgiCaptureStatic = true
			return dxgiSt.img, true
		}
		return nil, false // chưa có khung đầu: GDI lấp khung này
	}
	if hr < 0 || resource == 0 {
		// Khóa máy/đổi chế độ/mất quyền: hủy phiên, nghỉ rồi thử lại.
		dxgiTeardownLocked()
		dxgiSt.failUntil = time.Now().Add(2 * time.Second)
		return nil, false
	}
	defer func() {
		comCall(dxgiSt.dup, 14) // ReleaseFrame
		comRelease(resource)
	}()

	if info.accumulated == 0 && dxgiSt.hasFrame {
		// Chỉ con trỏ chuột di chuyển, hình desktop không đổi.
		dxgiCaptureStatic = true
		return dxgiSt.img, true
	}

	// Vùng thay đổi: có move rects hoặc không lấy được dirty rects
	// thì sao chép toàn khung cho chắc đúng.
	fullCopy := !dxgiSt.hasFrame
	var dirtyCount int
	if !fullCopy {
		var moveRequired uint32
		comCall(dxgiSt.dup, 10, 0, 0, uintptr(unsafe.Pointer(&moveRequired))) // GetFrameMoveRects
		var dirtyRequired uint32
		bufBytes := uint32(len(dxgiSt.dirty) * int(unsafe.Sizeof(rectWin{})))
		hrDirty := int32(comCall(dxgiSt.dup, 9, uintptr(bufBytes),
			uintptr(unsafe.Pointer(&dxgiSt.dirty[0])),
			uintptr(unsafe.Pointer(&dirtyRequired)))) // GetFrameDirtyRects
		if moveRequired > 0 || hrDirty < 0 || dirtyRequired > bufBytes {
			fullCopy = true
		} else {
			dirtyCount = int(dirtyRequired) / int(unsafe.Sizeof(rectWin{}))
			if dirtyCount == 0 {
				dxgiCaptureStatic = true
				return dxgiSt.img, true
			}
		}
	}

	tex := comQI(resource, &iidID3D11Texture2D)
	if tex == 0 {
		dxgiSt.broken = true
		dxgiSt.failUntil = time.Now().Add(2 * time.Second)
		return nil, false
	}
	comCall(dxgiSt.ctx, 47, dxgiSt.staging, tex) // CopyResource GPU -> staging
	comRelease(tex)

	var mapped d3d11Mapped
	hr = int32(comCall(dxgiSt.ctx, 14, dxgiSt.staging, 0, d3d11MapRead, 0,
		uintptr(unsafe.Pointer(&mapped)))) // Map
	if hr < 0 || mapped.data == 0 || int(mapped.rowPitch) < dxgiSt.w*4 {
		if hr >= 0 {
			comCall(dxgiSt.ctx, 15, dxgiSt.staging, 0) // Unmap
		}
		dxgiSt.broken = true
		dxgiSt.failUntil = time.Now().Add(2 * time.Second)
		return nil, false
	}
	img := dxgiSt.img
	// Slice staging tạo một lần cho cả khung thay vì mỗi vùng thay đổi.
	srcAll := unsafe.Slice((*byte)(unsafe.Pointer(mapped.data)),
		int(mapped.rowPitch)*dxgiSt.h)
	copyRect := func(r rectWin) {
		x0, y0 := int(r.left), int(r.top)
		x1, y1 := int(r.right), int(r.bottom)
		if x0 < 0 {
			x0 = 0
		}
		if y0 < 0 {
			y0 = 0
		}
		if x1 > dxgiSt.w {
			x1 = dxgiSt.w
		}
		if y1 > dxgiSt.h {
			y1 = dxgiSt.h
		}
		// Nhìn vùng staging như slice byte rồi sao chép theo hàng,
		// hoán R/B bằng phép toán 32-bit: nhanh hơn nhiều lần so với
		// đọc từng byte qua unsafe.Pointer.
		src := srcAll
		for y := y0; y < y1; y++ {
			srcRow := y*int(mapped.rowPitch) + x0*4
			dstRow := y*img.Stride + x0*4
			n := (x1 - x0) * 4
			copy(img.Pix[dstRow:dstRow+n], src[srcRow:srcRow+n])
			row := img.Pix[dstRow : dstRow+n]
			for i := 0; i+3 < len(row); i += 4 {
				row[i], row[i+2] = row[i+2], row[i]
				row[i+3] = 255
			}
		}
	}
	if fullCopy {
		copyRect(rectWin{0, 0, int32(dxgiSt.w), int32(dxgiSt.h)})
	} else {
		for i := 0; i < dirtyCount; i++ {
			copyRect(dxgiSt.dirty[i])
		}
	}
	comCall(dxgiSt.ctx, 15, dxgiSt.staging, 0) // Unmap
	dxgiSt.hasFrame = true
	return img, true
}

// captureWasStatic báo khung chụp gần nhất là tĩnh theo DXGI (vòng hình
// bỏ qua băm toàn khung). Chỉ đọc ngay sau captureScreen cùng luồng.
func captureWasStatic() bool { return dxgiCaptureStatic }
