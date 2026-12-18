package main

// Truyền file hai chiều theo giao thức v2:
//   text {"t":"file-begin","id":"8 ký tự","name":"...","size":N}
//   binary 0x02 + 8 byte ASCII id + chunk dữ liệu (tối đa 256KB)
//   text {"t":"file-end","id":"..."} -> phía nhận trả {"t":"file-done",...}
//   text {"t":"file-cancel","id":"..."} hủy, xóa file dở.

import (
	crand "crypto/rand"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const fileChunkSize = 256 * 1024

// ---------- Nhận file ----------

type incomingFile struct {
	id        string
	name      string
	size      int64
	received  int64
	path      string
	f         *os.File
	lastPrint int64
}

type fileReceiver struct {
	mu    sync.Mutex
	files map[string]*incomingFile
}

func newFileReceiver() *fileReceiver {
	return &fileReceiver{files: make(map[string]*incomingFile)}
}

// downloadDir chọn thư mục lưu file nhận: Downloads của người dùng,
// không ghi được thì thư mục con DieuKhienXa cạnh file exe.
func downloadDir() string {
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		d := filepath.Join(home, "Downloads")
		if err := os.MkdirAll(d, 0o755); err == nil {
			probe := filepath.Join(d, ".dieukhienxa-probe")
			if f, err := os.Create(probe); err == nil {
				f.Close()
				os.Remove(probe)
				return d
			}
		}
	}
	exe, err := os.Executable()
	base := "."
	if err == nil {
		base = filepath.Dir(exe)
	}
	d := filepath.Join(base, "DieuKhienXa")
	_ = os.MkdirAll(d, 0o755)
	return d
}

// safeFileName chỉ giữ tên file thuần, bỏ mọi thành phần đường dẫn
// để phía gửi không ghi được ra ngoài thư mục Downloads.
func safeFileName(name string) string {
	name = strings.ReplaceAll(name, "\\", "/")
	name = filepath.Base(name)
	name = strings.TrimSpace(name)
	if name == "" || name == "." || name == ".." || name == "/" {
		name = "file-nhan"
	}
	return name
}

// uniquePath chống ghi đè: "ten.txt" -> "ten (1).txt", "ten (2).txt"...
func uniquePath(dir, name string) string {
	ext := filepath.Ext(name)
	stem := strings.TrimSuffix(name, ext)
	p := filepath.Join(dir, name)
	for i := 1; ; i++ {
		if _, err := os.Stat(p); os.IsNotExist(err) {
			return p
		}
		p = filepath.Join(dir, fmt.Sprintf("%s (%d)%s", stem, i, ext))
	}
}

func (r *fileReceiver) begin(id, name string, size int64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if old, ok := r.files[id]; ok { // id trùng: đóng file dở cũ
		old.f.Close()
		os.Remove(old.path)
		delete(r.files, id)
	}
	safe := safeFileName(name)
	path := uniquePath(downloadDir(), safe)
	f, err := os.Create(path)
	if err != nil {
		fmt.Printf("Không tạo được file nhận %s: %v\n", path, err)
		return
	}
	r.files[id] = &incomingFile{id: id, name: safe, size: size, path: path, f: f}
	fmt.Printf("Đang nhận file %s (%s)...\n", safe, humanSize(size))
}

// chunk nhận payload binary đã gồm byte 0x02 + 8 byte id + dữ liệu.
func (r *fileReceiver) chunk(payload []byte) {
	if len(payload) < 9 {
		return
	}
	id := string(payload[1:9])
	data := payload[9:]
	r.mu.Lock()
	defer r.mu.Unlock()
	in, ok := r.files[id]
	if !ok {
		return
	}
	n, err := in.f.Write(data)
	in.received += int64(n)
	if err != nil {
		fmt.Printf("Lỗi ghi file %s: %v\n", in.name, err)
	}
	if in.received-in.lastPrint >= 1024*1024 || (in.size > 0 && in.received >= in.size) {
		in.lastPrint = in.received
		if in.size > 0 {
			fmt.Printf("  Nhận %s: %d%% (%s/%s)\n", in.name,
				in.received*100/in.size, humanSize(in.received), humanSize(in.size))
		} else {
			fmt.Printf("  Nhận %s: %s\n", in.name, humanSize(in.received))
		}
	}
}

// end đóng file, trả về (đường dẫn, ok) để phía gọi gửi file-done.
func (r *fileReceiver) end(id string) (string, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	in, ok := r.files[id]
	if !ok {
		return "", false
	}
	delete(r.files, id)
	err := in.f.Close()
	good := err == nil && (in.size <= 0 || in.received == in.size)
	if good {
		fmt.Printf("Đã nhận xong file %s (%s). Đã lưu tại: %s\n",
			in.name, humanSize(in.received), in.path)
	} else {
		fmt.Printf("Nhận file %s chưa trọn vẹn: nhận %s/%s, lỗi đóng file: %v. File dở tại: %s\n",
			in.name, humanSize(in.received), humanSize(in.size), err, in.path)
	}
	return in.path, good
}

func (r *fileReceiver) cancel(id string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if in, ok := r.files[id]; ok {
		delete(r.files, id)
		in.f.Close()
		os.Remove(in.path)
		fmt.Printf("Phía kia đã hủy gửi file %s, đã xóa file dở.\n", in.name)
	}
}

// cleanupAll xóa mọi file đang nhận dở khi phiên kết nối kết thúc.
func (r *fileReceiver) cleanupAll() {
	r.mu.Lock()
	defer r.mu.Unlock()
	for id, in := range r.files {
		in.f.Close()
		os.Remove(in.path)
		fmt.Printf("Kết nối rớt giữa chừng, đã xóa file nhận dở %s.\n", in.name)
		delete(r.files, id)
	}
}

// ---------- Gửi file ----------

func randomFileID() string {
	const letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
	b := make([]byte, 8)
	if _, err := crand.Read(b); err != nil {
		for i := range b {
			b[i] = letters[time.Now().UnixNano()%int64(len(letters))]
		}
		return string(b)
	}
	for i := range b {
		b[i] = letters[int(b[i])%len(letters)]
	}
	return string(b)
}

// sendFileToViewer gửi một file sang viewer, chờ file-done tối đa 60 giây.
// doneChans là bảng chờ xác nhận của phiên, do luồng nhận điền vào.
func sendFileToViewer(ws *wsConn, path string, doneChans *sync.Map) error {
	info, err := os.Stat(path)
	if err != nil {
		return fmt.Errorf("không mở được file %s: %v", path, err)
	}
	if info.IsDir() {
		return fmt.Errorf("%s là thư mục, chỉ gửi được file", path)
	}
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()

	id := randomFileID()
	name := filepath.Base(path)
	size := info.Size()
	done := make(chan bool, 1)
	doneChans.Store(id, done)
	defer doneChans.Delete(id)

	begin, _ := json.Marshal(map[string]any{
		"t": "file-begin", "id": id, "name": name, "size": size,
	})
	if err := ws.writeText(string(begin)); err != nil {
		return err
	}
	fmt.Printf("Đang gửi file %s (%s) sang máy kia...\n", name, humanSize(size))

	buf := make([]byte, 1+8+fileChunkSize)
	buf[0] = 0x02
	copy(buf[1:9], id)
	var sent int64
	var lastPrint int64
	for {
		n, rerr := f.Read(buf[9:])
		if n > 0 {
			if err := ws.writeBinary(buf[:9+n]); err != nil {
				cancel, _ := json.Marshal(map[string]any{"t": "file-cancel", "id": id})
				_ = ws.writeText(string(cancel))
				return fmt.Errorf("rớt kết nối khi đang gửi %s: %v", name, err)
			}
			sent += int64(n)
			if sent-lastPrint >= 1024*1024 || sent >= size {
				lastPrint = sent
				if size > 0 {
					fmt.Printf("  Gửi %s: %d%% (%s/%s)\n", name,
						sent*100/size, humanSize(sent), humanSize(size))
				}
			}
		}
		if rerr == io.EOF {
			break
		}
		if rerr != nil {
			cancel, _ := json.Marshal(map[string]any{"t": "file-cancel", "id": id})
			_ = ws.writeText(string(cancel))
			return fmt.Errorf("lỗi đọc file %s: %v", name, rerr)
		}
	}
	end, _ := json.Marshal(map[string]any{"t": "file-end", "id": id})
	if err := ws.writeText(string(end)); err != nil {
		return err
	}
	select {
	case ok := <-done:
		if ok {
			fmt.Printf("Máy kia đã nhận xong file %s.\n", name)
		} else {
			fmt.Printf("Máy kia báo nhận file %s không trọn vẹn.\n", name)
		}
	case <-time.After(60 * time.Second):
		fmt.Printf("Đã gửi hết file %s nhưng máy kia không xác nhận (có thể bản app cũ chưa hỗ trợ nhận file).\n", name)
	}
	return nil
}

func humanSize(n int64) string {
	switch {
	case n < 1024:
		return fmt.Sprintf("%d B", n)
	case n < 1024*1024:
		return fmt.Sprintf("%.1f KB", float64(n)/1024)
	case n < 1024*1024*1024:
		return fmt.Sprintf("%.1f MB", float64(n)/(1024*1024))
	default:
		return fmt.Sprintf("%.2f GB", float64(n)/(1024*1024*1024))
	}
}
