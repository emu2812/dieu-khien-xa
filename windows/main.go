// Điều Khiển Xa — bản Windows: máy tính cho điện thoại/máy khác điều khiển từ xa.
// Mở chương trình là hiện mã kết nối + mật khẩu, chờ phía kia nhập vào để vào xem
// màn hình và điều khiển chuột/phím. Nhấn Ctrl+C để dừng.
package main

import (
	"bufio"
	"bytes"
	"crypto/rand"
	"encoding/json"
	"fmt"
	"hash/fnv"
	"image/jpeg"
	"math/big"
	"os"
	"os/signal"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

const (
	serverHost = "dieu-khien-xa.nguyenhailinh140101.workers.dev"
	maxWidth   = 1600
	jpegQuality = 60
	frameGap   = 84 * time.Millisecond // ~12 fps
)

type controlMsg struct {
	T  string  `json:"t"`
	X  float64 `json:"x"`
	Y  float64 `json:"y"`
	X1 float64 `json:"x1"`
	Y1 float64 `json:"y1"`
	X2 float64 `json:"x2"`
	Y2 float64 `json:"y2"`
	Ms int     `json:"ms"`
	B  string  `json:"b"`
	K  string  `json:"k"`
	S  string  `json:"s"`
	On   bool   `json:"on"`
	M    string `json:"m"`
	ID   string `json:"id"`
	Name string `json:"name"`
	Size int64  `json:"size"`
	OK   bool   `json:"ok"`
}

// sendQueue chứa đường dẫn file chờ gửi sang viewer (kéo thả lên exe
// hoặc gõ lệnh "gui <đường dẫn>" trong console).
var sendQueue = make(chan string, 64)

// audioAvailable: kết quả dò WASAPI loopback lúc khởi động, điền vào info.
var audioAvailable bool

func randomDigits(n int) string {
	out := make([]byte, n)
	for i := range out {
		v, err := rand.Int(rand.Reader, big.NewInt(10))
		if err != nil {
			v = big.NewInt(int64(time.Now().UnixNano() % 10))
		}
		out[i] = byte('0' + v.Int64())
	}
	return string(out)
}

func main() {
	initPlatform()

	code := randomDigits(6)
	pass := randomDigits(4)
	name, _ := os.Hostname()
	if name == "" {
		name = "May tinh Windows"
	}

	fmt.Println("==============================================")
	fmt.Println("  ĐIỀU KHIỂN XA — máy tính này đang chờ kết nối")
	fmt.Println("==============================================")
	fmt.Printf("  Mã kết nối: %s\n", code)
	fmt.Printf("  Mật khẩu:   %s\n", pass)
	fmt.Println("  Nhập mã và mật khẩu này trên điện thoại")
	fmt.Println("  hoặc máy tính kia để điều khiển máy này.")
	fmt.Println("  Gửi file sang máy kia: kéo file thả lên file")
	fmt.Println("  chương trình này, hoặc gõ: gui <đường dẫn file>")
	fmt.Println("  Nhấn Ctrl+C để dừng.")
	fmt.Println("----------------------------------------------")

	// Dò âm thanh loopback một lần để báo đúng trong info.
	var audioMsg string
	audioAvailable, audioMsg = probeAudio()
	if audioAvailable {
		fmt.Printf("Âm thanh máy tính: sẵn sàng phát sang máy kia (%s).\n", audioMsg)
	} else {
		fmt.Printf("Âm thanh máy tính: không phát được (%s). Chương trình vẫn chạy bình thường.\n", audioMsg)
	}
	fmt.Println("----------------------------------------------")

	// File kéo thả lên exe đến qua tham số dòng lệnh: xếp hàng gửi
	// ngay khi có viewer kết nối.
	for _, arg := range os.Args[1:] {
		fmt.Printf("Đã xếp hàng gửi file: %s\n", arg)
		sendQueue <- arg
	}
	go consoleCommands()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, os.Interrupt)
	go func() {
		<-stop
		fmt.Println("\nĐã dừng Điều Khiển Xa.")
		os.Exit(0)
	}()

	// Vòng lặp kết nối lại: giữ nguyên mã + mật khẩu suốt phiên chạy.
	backoff := 2 * time.Second
	for {
		err := runSession(code, pass, name)
		if err != nil {
			fmt.Printf("Mất kết nối (%v). Đang kết nối lại sau %s...\n", err, backoff)
		}
		time.Sleep(backoff)
		if backoff < 30*time.Second {
			backoff *= 2
		}
	}
}

// runSession chạy một phiên WebSocket tới khi rớt; trả lỗi để vòng ngoài nối lại.
func runSession(code, pass, name string) error {
	path := fmt.Sprintf("/ws?role=host&code=%s&pass=%s", code, pass)
	ws, err := dialWS(serverHost, path)
	if err != nil {
		return err
	}
	defer ws.conn.Close()
	fmt.Println("Đã kết nối máy chủ. Đang chờ kết nối...")

	var peerOn atomic.Bool
	done := make(chan error, 1)
	sessDone := make(chan struct{})
	defer close(sessDone)

	receiver := newFileReceiver()
	defer receiver.cleanupAll()
	var doneChans sync.Map // id file đang gửi -> chan bool chờ file-done

	// Điều khiển luồng âm thanh loopback theo yêu cầu của viewer.
	var audioMu sync.Mutex
	var audioStop chan struct{}
	stopAudio := func() {
		audioMu.Lock()
		defer audioMu.Unlock()
		if audioStop != nil {
			close(audioStop)
			audioStop = nil
		}
	}
	defer stopAudio()
	startAudio := func() {
		audioMu.Lock()
		defer audioMu.Unlock()
		if audioStop != nil {
			return
		}
		if !audioAvailable {
			fmt.Println("Máy kia yêu cầu âm thanh nhưng máy này không phát được âm thanh.")
			return
		}
		stop := make(chan struct{})
		audioStop = stop
		go func() {
			err := streamAudio(stop, func(pcm []byte) error {
				payload := make([]byte, 1+len(pcm))
				payload[0] = 0x03
				copy(payload[1:], pcm)
				return ws.writeBinary(payload)
			})
			audioMu.Lock()
			if audioStop == stop {
				audioStop = nil
			}
			audioMu.Unlock()
			if err != nil {
				fmt.Println("Luồng âm thanh dừng:", err)
			}
		}()
	}

	// Luồng gửi file xếp hàng (kéo thả / lệnh gui) khi có viewer.
	go func() {
		for {
			var path string
			select {
			case <-sessDone:
				return
			case path = <-sendQueue:
			}
			// Chờ viewer vào; phiên rớt thì trả file về hàng đợi.
			for !peerOn.Load() {
				select {
				case <-sessDone:
					select {
					case sendQueue <- path:
					default:
					}
					return
				case <-time.After(200 * time.Millisecond):
				}
			}
			if _, err := os.Stat(path); err != nil {
				fmt.Printf("Không gửi được file %s: %v\n", path, err)
				continue
			}
			if err := sendFileToViewer(ws, path, &doneChans); err != nil {
				fmt.Println("Gửi file lỗi:", err)
				select {
				case sendQueue <- path:
				default:
				}
				return // phiên coi như đã rớt, để phiên mới gửi lại
			}
		}
	}()

	// Luồng nhận lệnh điều khiển.
	go func() {
		for {
			msg, err := ws.readMessage()
			if err != nil {
				done <- err
				return
			}
			if msg.opcode == opBinary {
				// Binary v2: byte đầu phân loại. Host chỉ nhận chunk file 0x02.
				if len(msg.payload) > 0 && msg.payload[0] == 0x02 {
					receiver.chunk(msg.payload)
				}
				continue
			}
			if msg.opcode != opText {
				continue
			}
			var cm controlMsg
			if err := json.Unmarshal(msg.payload, &cm); err != nil {
				continue
			}
			switch cm.T {
			case "peer":
				if cm.On {
					peerOn.Store(true)
					fmt.Println("Có người đã kết nối vào máy này.")
					w, h := screenSize()
					info, _ := json.Marshal(map[string]any{
						"t": "info", "w": w, "h": h, "name": name, "kind": "pc",
						"audio": audioAvailable,
					})
					_ = ws.writeText(string(info))
				} else {
					peerOn.Store(false)
					stopAudio()
					fmt.Println("Người điều khiển đã ngắt kết nối. Đang chờ kết nối...")
				}
			case "err":
				fmt.Println("Máy chủ báo lỗi:", cm.M)
			case "pong":
				// nhịp giữ kết nối, bỏ qua
			case "tap":
				doTap(cm.X, cm.Y)
			case "down":
				doDown(cm.X, cm.Y)
			case "move":
				doMove(cm.X, cm.Y)
			case "up":
				doUp(cm.X, cm.Y)
			case "swipe":
				go doSwipe(cm.X1, cm.Y1, cm.X2, cm.Y2, cm.Ms)
			case "btn":
				doButton(cm.B)
			case "key":
				doKey(cm.K)
			case "text":
				doText(cm.S)
			case "file-begin":
				receiver.begin(cm.ID, cm.Name, cm.Size)
			case "file-end":
				_, ok := receiver.end(cm.ID)
				doneMsg, _ := json.Marshal(map[string]any{
					"t": "file-done", "id": cm.ID, "ok": ok,
				})
				_ = ws.writeText(string(doneMsg))
			case "file-cancel":
				receiver.cancel(cm.ID)
			case "file-done":
				if ch, found := doneChans.Load(cm.ID); found {
					select {
					case ch.(chan bool) <- cm.OK:
					default:
					}
				}
			case "audio":
				if cm.On {
					startAudio()
				} else {
					stopAudio()
					fmt.Println("Máy kia đã tắt âm thanh.")
				}
			}
		}
	}()

	// Luồng ping giữ kết nối mỗi 20 giây.
	go func() {
		t := time.NewTicker(20 * time.Second)
		defer t.Stop()
		for range t.C {
			if err := ws.writeText(`{"t":"ping"}`); err != nil {
				return
			}
		}
	}()

	// Luồng gửi hình: tối đa ~12 fps, chỉ khi khung thay đổi đáng kể
	// hoặc tối thiểu 1 khung/giây để phía kia biết máy còn sống.
	var lastHash uint64
	var lastSent time.Time
	ticker := time.NewTicker(frameGap)
	defer ticker.Stop()
	for {
		select {
		case err := <-done:
			return err
		case <-ticker.C:
			if !peerOn.Load() {
				continue
			}
			img, err := captureScreen()
			if err != nil {
				continue
			}
			h := frameHash(img.Pix)
			now := time.Now()
			if h == lastHash && now.Sub(lastSent) < time.Second {
				continue
			}
			small := scaleDown(img, maxWidth)
			var buf bytes.Buffer
			if err := jpeg.Encode(&buf, small, &jpeg.Options{Quality: jpegQuality}); err != nil {
				continue
			}
			payload := make([]byte, 1+buf.Len())
			payload[0] = 0x01 // khung hình JPEG theo giao thức v2
			copy(payload[1:], buf.Bytes())
			if err := ws.writeBinary(payload); err != nil {
				return err
			}
			lastHash = h
			lastSent = now
		}
	}
}

// frameHash lấy mẫu điểm ảnh rải khắp khung để phát hiện thay đổi nhanh, rẻ.
func frameHash(pix []byte) uint64 {
	h := fnv.New64a()
	step := len(pix) / 4096
	if step < 4 {
		step = 4
	}
	// Làm tròn step về bội số của 4 để luôn lấy đúng đầu một điểm ảnh.
	step = (step / 4) * 4
	var sample [4]byte
	for i := 0; i+3 < len(pix); i += step {
		copy(sample[:], pix[i:i+4])
		h.Write(sample[:])
	}
	return h.Sum64()
}

// consoleCommands đọc lệnh gõ trong cửa sổ console:
//   gui <đường dẫn file>   gửi file sang máy đang điều khiển
func consoleCommands() {
	sc := bufio.NewScanner(os.Stdin)
	sc.Buffer(make([]byte, 0, 64*1024), 1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" {
			continue
		}
		lower := strings.ToLower(line)
		var path string
		switch {
		case strings.HasPrefix(lower, "gui "):
			path = strings.TrimSpace(line[4:])
		case strings.HasPrefix(lower, "send "):
			path = strings.TrimSpace(line[5:])
		default:
			fmt.Println("Lệnh chưa hiểu. Gõ: gui <đường dẫn file> để gửi file sang máy kia.")
			continue
		}
		path = strings.Trim(path, "\"")
		if path == "" {
			fmt.Println("Thiếu đường dẫn file. Ví dụ: gui C:\\Users\\Ban\\Downloads\\tai-lieu.pdf")
			continue
		}
		fmt.Printf("Đã xếp hàng gửi file: %s\n", path)
		sendQueue <- path
	}
}
