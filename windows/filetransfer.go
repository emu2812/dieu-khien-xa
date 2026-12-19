package main

// Truyền file hai chiều theo giao thức v2:
//   text {"t":"file-begin","id":"8 ký tự","name":"...","size":N}
//   binary 0x02 + 8 byte ASCII id + chunk dữ liệu (tối đa 256KB)
//   text {"t":"file-end","id":"..."} -> phía nhận trả {"t":"file-done",...}
//   text {"t":"file-cancel","id":"..."} hủy, xóa file dở.

import (
	"archive/zip"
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
	bad       bool // nhận vượt dung lượng tuyên bố hoặc lỗi ghi
}

// partialPath: file nhận dở giữ lại để nối tiếp (v7). Tên gồm cả dung lượng
// để chỉ nối đúng file trùng tên+dung lượng.
func partialPath(dir, safe string, size int64) string {
	return filepath.Join(dir, fmt.Sprintf("%s.%d.dangnhan", safe, size))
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
var (
	dlMu    sync.Mutex
	dlCache string
)

func downloadDir() string {
	dlMu.Lock()
	defer dlMu.Unlock()
	if dlCache != "" {
		return dlCache
	}
	dlCache = downloadDirNow()
	return dlCache
}

func downloadDirNow() string {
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

// begin mở file nhận; nếu còn file dở trùng tên+dung lượng thì mở nối tiếp
// và trả số byte đã có (have) để phía gọi báo file-have cho phía gửi.
// offset là vị trí phía gửi tuyên bố sẽ gửi tiếp (0 nếu gửi từ đầu).
func (r *fileReceiver) begin(id, name string, size, offset int64) int64 {
	if size < 0 || size > 16<<30 {
		fmt.Printf("Từ chối nhận file %s: dung lượng tuyên bố không hợp lệ (%d byte).\n", name, size)
		return 0
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if old, ok := r.files[id]; ok { // id trùng trong cùng phiên: đóng, giữ file dở
		old.f.Close()
		delete(r.files, id)
	}
	safe := safeFileName(name)
	dir := downloadDir()
	path := partialPath(dir, safe, size)
	var have int64
	if info, err := os.Stat(path); err == nil && info.Size() > 0 && info.Size() <= size {
		have = info.Size()
	}
	if offset > 0 && offset < have {
		// Phía gửi gửi lại từ vị trí sớm hơn: cắt file dở về đúng vị trí đó.
		if err := os.Truncate(path, offset); err == nil {
			have = offset
		}
	}
	// offset > have: thiếu đoạn giữa, không nối được; báo have thật để
	// phía gửi (nếu chờ file-have) gửi lại từ have.
	f, err := os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o644)
	if err != nil {
		fmt.Printf("Không tạo được file nhận %s: %v\n", path, err)
		return 0
	}
	if have == 0 {
		// File dở cũ không dùng được (rỗng hoặc đã đủ) thì ghi lại từ đầu.
		_ = f.Truncate(0)
	}
	r.files[id] = &incomingFile{id: id, name: safe, size: size, received: have, path: path, f: f, lastPrint: have}
	if have > 0 {
		fmt.Printf("Nhận tiếp file %s từ %s/%s (đã có sẵn phần đầu).\n", safe, humanSize(have), humanSize(size))
	} else {
		fmt.Printf("Đang nhận file %s (%s)...\n", safe, humanSize(size))
	}
	return have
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
	if in.size > 0 && in.received+int64(len(data)) > in.size {
		// Gửi vượt dung lượng đã tuyên bố: cắt đúng phần thừa, đánh
		// dấu hỏng để file-done báo không trọn vẹn, không phình đĩa.
		keep := in.size - in.received
		if keep < 0 {
			keep = 0
		}
		data = data[:keep]
		in.bad = true
	}
	n, err := in.f.Write(data)
	in.received += int64(n)
	if err != nil {
		in.bad = true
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
// Nhận trọn vẹn thì đổi file tạm thành tên thật trong Downloads;
// chưa trọn thì giữ file tạm để lần sau nối tiếp (v7).
func (r *fileReceiver) end(id string) (string, bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	in, ok := r.files[id]
	if !ok {
		return "", false
	}
	delete(r.files, id)
	err := in.f.Close()
	good := err == nil && !in.bad && (in.size <= 0 || in.received == in.size)
	if !good {
		fmt.Printf("Nhận file %s chưa trọn vẹn: nhận %s/%s, lỗi đóng file: %v. Giữ phần đã nhận để nối tiếp lần sau.\n",
			in.name, humanSize(in.received), humanSize(in.size), err)
		return in.path, false
	}
	final := uniquePath(filepath.Dir(in.path), in.name)
	if rerr := os.Rename(in.path, final); rerr != nil {
		fmt.Printf("Đã nhận xong file %s nhưng đổi tên file tạm lỗi: %v. File tại: %s\n", in.name, rerr, in.path)
		return in.path, true
	}
	fmt.Printf("Đã nhận xong file %s (%s). Đã lưu tại: %s\n",
		in.name, humanSize(in.received), final)
	return final, true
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

// cleanupAll đóng mọi file đang nhận dở khi phiên kết nối kết thúc,
// GIỮ phần đã nhận trên đĩa để phiên sau nối tiếp (v7).
func (r *fileReceiver) cleanupAll() {
	r.mu.Lock()
	defer r.mu.Unlock()
	for id, in := range r.files {
		in.f.Close()
		fmt.Printf("Kết nối rớt giữa chừng, giữ %s/%s của file %s để nối tiếp lần sau.\n",
			humanSize(in.received), humanSize(in.size), in.name)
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

// zipDirectory nén thư mục thành file .zip tạm, trả đường dẫn file zip.
// Tên trong zip giữ cấu trúc thư mục con; file không đọc được thì bỏ qua
// và in cảnh báo, không hỏng cả lần gửi.
func zipDirectory(dir string) (string, error) {
	base := filepath.Base(filepath.Clean(dir))
	tmp, err := os.CreateTemp("", "dieukhienxa-"+base+"-*.zip")
	if err != nil {
		return "", err
	}
	zw := zip.NewWriter(tmp)
	walkErr := filepath.Walk(dir, func(p string, info os.FileInfo, err error) error {
		if err != nil {
			fmt.Printf("  Bỏ qua %s: %v\n", p, err)
			return nil
		}
		rel, rerr := filepath.Rel(filepath.Dir(filepath.Clean(dir)), p)
		if rerr != nil {
			return nil
		}
		rel = filepath.ToSlash(rel)
		if info.IsDir() {
			_, _ = zw.Create(rel + "/")
			return nil
		}
		hdr, herr := zip.FileInfoHeader(info)
		if herr != nil {
			return nil
		}
		hdr.Name = rel
		hdr.Method = zip.Deflate
		w, werr := zw.CreateHeader(hdr)
		if werr != nil {
			return nil
		}
		f, ferr := os.Open(p)
		if ferr != nil {
			fmt.Printf("  Bỏ qua file không mở được %s: %v\n", p, ferr)
			return nil
		}
		_, cerr := io.CopyBuffer(w, f, make([]byte, 256*1024))
		f.Close()
		if cerr != nil {
			fmt.Printf("  Lỗi nén %s: %v\n", p, cerr)
		}
		return nil
	})
	if err := zw.Close(); err != nil && walkErr == nil {
		walkErr = err
	}
	if err := tmp.Close(); err != nil && walkErr == nil {
		walkErr = err
	}
	if walkErr != nil {
		os.Remove(tmp.Name())
		return "", walkErr
	}
	return tmp.Name(), nil
}

// sendFileToViewer gửi một file (hoặc thư mục, tự nén zip) sang viewer,
// chờ file-have để nối tiếp phần còn thiếu (v7), chờ file-done tối đa 60 giây.
// doneChans/haveChans là bảng chờ của phiên, do luồng nhận điền vào.
func sendFileToViewer(ws *wsConn, path string, doneChans, haveChans *sync.Map) error {
	info, err := os.Stat(path)
	if err != nil {
		return fmt.Errorf("không mở được file %s: %v", path, err)
	}
	displayName := filepath.Base(filepath.Clean(path))
	sendPath := path
	if info.IsDir() {
		fmt.Printf("Đang nén thư mục %s thành %s.zip để gửi...\n", displayName, displayName)
		zipPath, zerr := zipDirectory(path)
		if zerr != nil {
			return fmt.Errorf("nén thư mục %s lỗi: %v", path, zerr)
		}
		defer os.Remove(zipPath)
		sendPath = zipPath
		displayName += ".zip"
		if info, err = os.Stat(sendPath); err != nil {
			return err
		}
	}
	return sendRegularFile(ws, sendPath, displayName, info.Size(), doneChans, haveChans)
}

func sendRegularFile(ws *wsConn, path, name string, size int64, doneChans, haveChans *sync.Map) error {
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()

	id := randomFileID()
	done := make(chan bool, 1)
	doneChans.Store(id, done)
	defer doneChans.Delete(id)
	haveCh := make(chan int64, 1)
	haveChans.Store(id, haveCh)
	defer haveChans.Delete(id)

	begin, _ := json.Marshal(map[string]any{
		"t": "file-begin", "id": id, "name": name, "size": size,
	})
	if err := ws.writeText(string(begin)); err != nil {
		return err
	}
	// Chờ ngắn file-have: phía nhận bản mới báo ngay số byte đã có;
	// phía nhận bản cũ không báo thì hết chờ rồi gửi từ đầu như cũ.
	var offset int64
	select {
	case have := <-haveCh:
		if have > 0 && have <= size {
			offset = have
		}
	case <-time.After(800 * time.Millisecond):
	}
	if offset > 0 {
		if _, err := f.Seek(offset, io.SeekStart); err != nil {
			offset = 0
			_, _ = f.Seek(0, io.SeekStart)
		} else {
			fmt.Printf("Máy kia đã có %s/%s của file %s, gửi tiếp phần còn thiếu.\n",
				humanSize(offset), humanSize(size), name)
		}
	}
	fmt.Printf("Đang gửi file %s (%s) sang máy kia...\n", name, humanSize(size))

	buf := make([]byte, 1+8+fileChunkSize)
	buf[0] = 0x02
	copy(buf[1:9], id)
	sent := offset
	lastPrint := offset
	for sent < size {
		n, rerr := f.Read(buf[9:])
		if n > 0 {
			if err := ws.writeBinary(buf[:9+n]); err != nil {
				// Không gửi file-cancel: giữ phần máy kia đã nhận để nối tiếp.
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
			fmt.Printf("Máy kia báo nhận file %s không trọn vẹn; gửi lại sẽ nối tiếp phần thiếu.\n", name)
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
