package main

// v11 học từ đối thủ phía Windows host:
//  - Khung hình ô lưới: chỉ gửi ô thay đổi (binary 0x05) thay vì cả khung,
//    khung đầy đủ 0x01 khi người mới vào/đổi màn hình/đổi chất lượng/~5 giây.
//  - Hồ sơ quyền host: Chỉ xem / Hỗ trợ / Toàn quyền, lưu cấu hình.

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"image"
	"image/jpeg"
	"sync"
	"sync/atomic"
)

// ---------- hồ sơ quyền ----------

const (
	profileView    int32 = 0 // Chỉ xem: không điều khiển/file/clipboard/hệ thống
	profileSupport int32 = 1 // Hỗ trợ: điều khiển + chat, không file/clipboard/hệ thống
	profileFull    int32 = 2 // Toàn quyền (mặc định, giữ hành vi cũ)
)

// hostProfile mặc định Toàn quyền để không đổi hành vi bản cũ.
var hostProfile atomic.Int32

func init() { hostProfile.Store(profileFull) }

func profileName(p int32) string {
	switch p {
	case profileView:
		return "Chỉ xem"
	case profileSupport:
		return "Hỗ trợ"
	default:
		return "Toàn quyền"
	}
}

func profileKey(p int32) string {
	switch p {
	case profileView:
		return "xem"
	case profileSupport:
		return "hotro"
	default:
		return "toanquyen"
	}
}

func parseProfile(s string) (int32, bool) {
	switch s {
	case "xem", "chixem", "view":
		return profileView, true
	case "hotro", "support":
		return profileSupport, true
	case "toanquyen", "full":
		return profileFull, true
	}
	return profileFull, false
}

// canControl: hồ sơ cho phép điều khiển chuột/phím (chưa tính viewOnly
// viewer tự bật, kiểm riêng ở nơi gọi như cũ).
func canControl() bool { return hostProfile.Load() >= profileSupport }

// canFileClipSys: file, clipboard, duyệt file, lệnh hệ thống, khóa nhập,
// màn hình đen chỉ ở hồ sơ Toàn quyền.
func canFileClipSys() bool { return hostProfile.Load() >= profileFull }

// ---------- khung hình ô lưới ----------

var tileBufPool = sync.Pool{New: func() any { return new(bytes.Buffer) }}

// tileGrid chọn lưới ~4x4 tới 8x6 tùy kích thước khung đã thu nhỏ.
func tileGrid(w, h int) (cols, rows int) {
	cols = w / 320
	if cols < 4 {
		cols = 4
	}
	if cols > 8 {
		cols = 8
	}
	rows = h / 270
	if rows < 4 {
		rows = 4
	}
	if rows > 6 {
		rows = 6
	}
	return cols, rows
}

// tileRect trả vùng pixel của ô index (theo hàng ngang) trong khung w×h.
func tileRect(w, h, cols, rows, index int) image.Rectangle {
	cx, cy := index%cols, index/cols
	x0 := cx * w / cols
	x1 := (cx + 1) * w / cols
	y0 := cy * h / rows
	y1 := (cy + 1) * h / rows
	return image.Rect(x0, y0, x1, y1)
}

// tileHash băm lấy mẫu điểm ảnh trong một ô (FNV-1a viết thẳng).
func tileHash(img *image.RGBA, r image.Rectangle) uint64 {
	h := uint64(14695981039346656037)
	stepX := r.Dx() / 24
	if stepX < 1 {
		stepX = 1
	}
	stepY := r.Dy() / 18
	if stepY < 1 {
		stepY = 1
	}
	for y := r.Min.Y; y < r.Max.Y; y += stepY {
		row := y * img.Stride
		for x := r.Min.X; x < r.Max.X; x += stepX {
			i := row + x*4
			h ^= uint64(img.Pix[i]) | uint64(img.Pix[i+1])<<8 | uint64(img.Pix[i+2])<<16
			h *= 1099511628211
		}
	}
	return h
}

// tileHashesInto băm mọi ô vào slice tái dùng của vòng hình.
func tileHashesInto(img *image.RGBA, cols, rows int, out []uint64) []uint64 {
	b := img.Bounds()
	if cap(out) < cols*rows {
		out = make([]uint64, cols*rows)
	}
	out = out[:cols*rows]
	for i := range out {
		out[i] = tileHash(img, tileRect(b.Dx(), b.Dy(), cols, rows, i))
	}
	return out
}

// encodeTile đóng gói một ô đổi theo PROTOCOL v11:
// 0x05 + [cols u8][rows u8][index u16 LE][x u16][y u16][w u16][h u16]
// [frameW u16][frameH u16] + JPEG của ô.
func encodeTile(img *image.RGBA, cols, rows, index, quality int) ([]byte, error) {
	b := img.Bounds()
	r := tileRect(b.Dx(), b.Dy(), cols, rows, index)
	buf := tileBufPool.Get().(*bytes.Buffer)
	buf.Reset()
	defer tileBufPool.Put(buf)
	buf.Write(make([]byte, 17)) // chừa chỗ tiêu đề, JPEG ghi nối sau
	if err := jpeg.Encode(buf, img.SubImage(r), &jpeg.Options{Quality: quality}); err != nil {
		return nil, err
	}
	payload := buf.Bytes()
	payload[0] = 0x05
	payload[1] = byte(cols)
	payload[2] = byte(rows)
	binary.LittleEndian.PutUint16(payload[3:], uint16(index))
	binary.LittleEndian.PutUint16(payload[5:], uint16(r.Min.X))
	binary.LittleEndian.PutUint16(payload[7:], uint16(r.Min.Y))
	binary.LittleEndian.PutUint16(payload[9:], uint16(r.Dx()))
	binary.LittleEndian.PutUint16(payload[11:], uint16(r.Dy()))
	binary.LittleEndian.PutUint16(payload[13:], uint16(b.Dx()))
	binary.LittleEndian.PutUint16(payload[15:], uint16(b.Dy()))
	// Sao chép ra khỏi buffer pool vì phía gọi gửi bất đồng bộ theo
	// thứ tự nhưng buffer được trả pool ngay khi hàm này kết thúc.
	out := make([]byte, len(payload))
	copy(out, payload)
	return out, nil
}

// profileBlockedMsg báo cho viewer biết lệnh bị hồ sơ quyền chặn.
func profileBlockedMsg() string {
	return fmt.Sprintf("Máy chủ đang ở hồ sơ quyền %q nên lệnh này bị chặn.", profileName(hostProfile.Load()))
}
